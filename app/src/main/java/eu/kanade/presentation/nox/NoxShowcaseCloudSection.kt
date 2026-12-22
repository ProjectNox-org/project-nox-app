package eu.kanade.presentation.nox

import android.content.Intent
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.Login
import androidx.compose.material.icons.outlined.OpenInBrowser
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import eu.kanade.domain.nox.NoxDeviceAuthState
import eu.kanade.domain.nox.NoxSiteAccountManager
import eu.kanade.domain.nox.ProjectNoxConstants
import eu.kanade.presentation.browse.components.NoxDeviceAuthDialog
import eu.kanade.presentation.browse.components.NoxSeasonRankingDialog
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.NumberFormat
import java.util.Locale
import tachiyomi.i18n.action_close
import tachiyomi.i18n.nox_cloud_account_desc
import tachiyomi.i18n.nox_cloud_account_title
import tachiyomi.i18n.nox_cloud_antifraud_quota
import tachiyomi.i18n.nox_cloud_device_current
import tachiyomi.i18n.nox_cloud_device_scopes
import tachiyomi.i18n.nox_cloud_devices_empty
import tachiyomi.i18n.nox_cloud_devices_title
import tachiyomi.i18n.nox_cloud_disconnect
import tachiyomi.i18n.nox_cloud_disconnected_toast
import tachiyomi.i18n.nox_cloud_offline_queue
import tachiyomi.i18n.nox_cloud_progress_title
import tachiyomi.i18n.nox_cloud_rank_number
import tachiyomi.i18n.nox_cloud_ranking_btn
import tachiyomi.i18n.nox_cloud_revoke
import tachiyomi.i18n.nox_cloud_session_revoked
import tachiyomi.i18n.nox_cloud_sessions_btn
import tachiyomi.i18n.nox_cloud_sign_in_cta
import tachiyomi.i18n.nox_cloud_sync_cd
import tachiyomi.i18n.nox_cloud_synced_toast
import tachiyomi.i18n.nox_cloud_view_site_profile
import tachiyomi.i18n.nox_cloud_xp_paused
import tachiyomi.i18n.nox_cloud_xp_unavailable
import tachiyomi.i18n.showcase_level_xp_line
import tachiyomi.i18n.showcase_ranking_active

private val CloudPurple = Color(0xFF2563EB)
private val CloudGoldDark = Color(0xFFFBBF24)
private val CloudGoldLight = Color(0xFFB45309)

@Composable
fun NoxShowcaseCloudSection(
    modifier: Modifier = Modifier,
) {
    val context = LocalContextAccessor()
    val scope = rememberCoroutineScope()
    val manager = remember { Injekt.get<NoxSiteAccountManager>() }
    val session by manager.session.collectAsState()
    val pendingSync by manager.pendingSyncCount.collectAsState()
    val authState by manager.deviceAuthState.collectAsState()
    val ranking by manager.ranking.collectAsState()
    val devices by manager.sessionsList.collectAsState()

    var showAuthDialog by remember { mutableStateOf(false) }
    var showRankingDialog by remember { mutableStateOf(false) }
    var showDevicesDialog by remember { mutableStateOf(false) }

    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val goldColor = if (isDark) CloudGoldDark else CloudGoldLight
    val cardColor = if (isDark) Color(0xFF0B1528) else Color(0xFFEFF6FF)
    val inkPrimary = if (isDark) Color.White else Color(0xFF0F172A)
    val inkSecondary = if (isDark) Color(0xFFBFDBFE) else Color(0xFF1D4ED8)
    val numberFmt = remember { NumberFormat.getIntegerInstance(Locale.getDefault()) }

    LaunchedEffect(Unit) {
        if (session != null) {
            manager.refreshProfile()
            manager.refreshSessions()
        }
    }

    LaunchedEffect(authState) {
        if (authState is NoxDeviceAuthState.Authorized) {
            manager.refreshProfile()
            manager.refreshSessions()
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp),
        shape = RoundedCornerShape(18.dp),
        color = cardColor,
        border = BorderStroke(
            width = 1.dp,
            color = CloudPurple.copy(alpha = if (isDark) 0.55f else 0.30f),
        ),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            val s = session
            if (s == null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_project_schicksal),
                        contentDescription = stringResource(MR.strings.nox_cloud_account_title),
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(MR.strings.nox_cloud_account_title),
                            color = inkPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                        Text(
                            text = stringResource(MR.strings.nox_cloud_account_desc),
                            color = inkSecondary,
                            fontSize = 11.sp,
                            maxLines = 2,
                        )
                    }
                }
                Button(
                    onClick = { showAuthDialog = true },
                    modifier = Modifier.fillMaxWidth(),
                    colors = ButtonDefaults.buttonColors(containerColor = CloudPurple, contentColor = Color.White),
                ) {
                    Icon(Icons.Outlined.Login, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(stringResource(MR.strings.nox_cloud_sign_in_cta), fontWeight = FontWeight.SemiBold)
                }
            } else {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    val siteAvatarUrl = s.avatarUrl.takeIf { it.isNotBlank() }
                    Surface(
                        modifier = Modifier.size(36.dp),
                        shape = CircleShape,
                        color = CloudPurple.copy(alpha = 0.20f),
                        border = BorderStroke(1.dp, CloudPurple.copy(alpha = 0.55f)),
                    ) {
                        if (siteAvatarUrl != null) {
                            AsyncImage(
                                model = siteAvatarUrl,
                                contentDescription = s.displayName.ifBlank { s.username },
                                modifier = Modifier.clip(CircleShape),
                            )
                        } else {
                            Image(
                                painter = painterResource(id = R.drawable.ic_project_schicksal),
                                contentDescription = s.displayName.ifBlank { s.username },
                                modifier = Modifier.clip(CircleShape),
                            )
                        }
                    }
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = s.displayName.ifBlank { s.username },
                            color = inkPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        val titleSuffix = s.equippedTitle.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                        Text(
                            text = "@${s.username}$titleSuffix",
                            color = inkSecondary,
                            fontSize = 11.sp,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(MR.strings.nox_cloud_progress_title),
                            color = inkSecondary,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                        Text(
                            text = "${stringResource(MR.strings.showcase_level_xp_line, s.level)} · ${numberFmt.format(s.xp)} XP",
                            color = goldColor,
                            fontWeight = FontWeight.Bold,
                            fontSize = 15.sp,
                        )
                    }
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val rankTxt = if (s.rankPosition > 0) {
                            stringResource(MR.strings.nox_cloud_rank_number, s.rankPosition)
                        } else {
                            stringResource(MR.strings.showcase_ranking_active)
                        }
                        Surface(
                            color = goldColor.copy(alpha = 0.14f),
                            shape = RoundedCornerShape(8.dp),
                        ) {
                            Text(
                                text = rankTxt,
                                color = goldColor,
                                fontWeight = FontWeight.Bold,
                                fontSize = 11.sp,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            )
                        }
                        val syncedToast = stringResource(MR.strings.nox_cloud_synced_toast)
                        IconButton(
                            onClick = {
                                scope.launch {
                                    manager.flushOfflineQueue()
                                    manager.refreshProfile()
                                    context.toast(syncedToast)
                                }
                            },
                        ) {
                            Icon(
                                Icons.Outlined.Sync,
                                contentDescription = stringResource(MR.strings.nox_cloud_sync_cd),
                                tint = inkSecondary,
                            )
                        }
                    }
                }

                LinearProgressIndicator(
                    progress = { (s.progressPercent.coerceIn(0, 100) / 100f) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(6.dp)
                        .clip(CircleShape),
                    color = goldColor,
                    trackColor = if (isDark) Color.White.copy(alpha = 0.14f) else Color(0xFF6D28D9).copy(alpha = 0.16f),
                )

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = if (s.xpEligible) {
                            stringResource(
                                MR.strings.nox_cloud_antifraud_quota,
                                s.hourlyUsed,
                                s.hourlyLimit,
                                s.dailyUsed,
                                s.dailyLimit,
                            )
                        } else {
                            stringResource(
                                MR.strings.nox_cloud_xp_paused,
                                s.xpReason.ifBlank { stringResource(MR.strings.nox_cloud_xp_unavailable) },
                            )
                        },
                        color = inkSecondary,
                        fontSize = 11.sp,
                    )
                    if (pendingSync > 0) {
                        Text(
                            text = stringResource(MR.strings.nox_cloud_offline_queue, pendingSync),
                            color = goldColor,
                            fontSize = 11.sp,
                            fontWeight = FontWeight.SemiBold,
                        )
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    OutlinedButton(
                        onClick = { showRankingDialog = true },
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, CloudPurple.copy(alpha = 0.55f)),
                    ) {
                        Icon(
                            Icons.Outlined.EmojiEvents,
                            contentDescription = null,
                            tint = goldColor,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(MR.strings.nox_cloud_ranking_btn), color = inkPrimary, fontSize = 12.sp, maxLines = 1)
                    }
                    OutlinedButton(
                        onClick = {
                            scope.launch { manager.refreshSessions() }
                            showDevicesDialog = true
                        },
                        modifier = Modifier.weight(1f),
                        border = BorderStroke(1.dp, CloudPurple.copy(alpha = 0.55f)),
                    ) {
                        Icon(
                            Icons.Outlined.Devices,
                            contentDescription = null,
                            tint = inkSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(MR.strings.nox_cloud_sessions_btn), color = inkPrimary, fontSize = 12.sp, maxLines = 1)
                    }
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        onClick = {
                            val targetUrl = s.profileUrl.ifBlank { "${ProjectNoxConstants.OFFICIAL_SITE_URL}/perfil" }
                            runCatching { context.startActivity(Intent(Intent.ACTION_VIEW, targetUrl.toUri())) }
                        },
                    ) {
                        Icon(
                            Icons.Outlined.OpenInBrowser,
                            contentDescription = null,
                            tint = inkSecondary,
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(stringResource(MR.strings.nox_cloud_view_site_profile), color = inkSecondary, fontSize = 12.sp)
                    }
                    val disconnectedToast = stringResource(MR.strings.nox_cloud_disconnected_toast)
                    TextButton(
                        onClick = {
                            scope.launch {
                                manager.logout()
                                context.toast(disconnectedToast)
                            }
                        },
                    ) {
                        Icon(
                            Icons.AutoMirrored.Outlined.Logout,
                            contentDescription = null,
                            tint = if (isDark) Color(0xFFFCA5A5) else Color(0xFFB91C1C),
                            modifier = Modifier.size(16.dp),
                        )
                        Spacer(Modifier.width(4.dp))
                        Text(
                            stringResource(MR.strings.nox_cloud_disconnect),
                            color = if (isDark) Color(0xFFFCA5A5) else Color(0xFFB91C1C),
                            fontSize = 12.sp,
                        )
                    }
                }
            }
        }
    }

    if (showAuthDialog) {
        NoxDeviceAuthDialog(
            onDirectLogin = manager::loginWithCredentials,
            onRecoverPassword = manager::requestPasswordRecovery,
            onLoginSuccess = { showAuthDialog = false },
            onDismiss = { showAuthDialog = false },
        )
    }

    if (showRankingDialog) {
        NoxSeasonRankingDialog(
            ranking = ranking,
            onRefresh = { scope.launch { manager.refreshRanking() } },
            onDismiss = { showRankingDialog = false },
        )
    }

    if (showDevicesDialog) {
        AlertDialog(
            onDismissRequest = { showDevicesDialog = false },
            title = {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    Icon(Icons.Outlined.VerifiedUser, contentDescription = null, tint = CloudPurple)
                    Text(stringResource(MR.strings.nox_cloud_devices_title, devices.size))
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (devices.isEmpty()) {
                        Text(
                            text = stringResource(MR.strings.nox_cloud_devices_empty),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
                        val revokedToast = stringResource(MR.strings.nox_cloud_session_revoked)
                        devices.take(8).forEach { dev ->
                            val cleanDevName = dev.deviceName
                                .replace(Regex("^unknown\\s+", RegexOption.IGNORE_CASE), "")
                                .trim()
                                .ifBlank { dev.clientKind }
                            Surface(
                                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                shape = RoundedCornerShape(10.dp),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = if (dev.isCurrent) {
                                                stringResource(MR.strings.nox_cloud_device_current, cleanDevName)
                                            } else {
                                                cleanDevName
                                            },
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = stringResource(
                                                MR.strings.nox_cloud_device_scopes,
                                                dev.clientKind,
                                                dev.scopes.size,
                                            ),
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                val ok = manager.revokeRemoteSession(dev.id)
                                                if (ok) context.toast(revokedToast)
                                            }
                                        },
                                    ) {
                                        Text(stringResource(MR.strings.nox_cloud_revoke), color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                                    }
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                Button(onClick = { showDevicesDialog = false }) {
                    Text(stringResource(MR.strings.action_close))
                }
            },
        )
    }
}

@Composable
private fun LocalContextAccessor(): android.content.Context = androidx.compose.ui.platform.LocalContext.current
