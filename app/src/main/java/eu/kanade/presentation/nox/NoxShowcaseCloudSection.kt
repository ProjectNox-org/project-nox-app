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

private val CloudPurple = Color(0xFF7C3AED)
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
    val cardColor = if (isDark) Color(0xFF140D26) else Color(0xFFF5F0FF)
    val inkPrimary = if (isDark) Color.White else Color(0xFF1E1038)
    val inkSecondary = if (isDark) Color(0xFFD8B4FE) else Color(0xFF5B21B6)
    val numberFmt = remember { NumberFormat.getIntegerInstance(Locale.forLanguageTag("pt-BR")) }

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
                        painter = painterResource(id = R.drawable.ic_nox_large),
                        contentDescription = "Project Nox",
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Conta Oficial Project Nox",
                            color = inkPrimary,
                            fontWeight = FontWeight.Bold,
                            fontSize = 14.sp,
                        )
                        Text(
                            text = "Conecte para sincronizar histórico, catálogo +18 e ganhar XP real",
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
                    Text("Entrar na minha conta Project Nox", fontWeight = FontWeight.SemiBold)
                }
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "Progresso na Conta Project Nox",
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
                        val rankTxt = if (s.rankPosition > 0) "Ranking #${s.rankPosition}" else stringResource(MR.strings.showcase_ranking_active)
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
                        IconButton(
                            onClick = {
                                scope.launch {
                                    manager.flushOfflineQueue()
                                    manager.refreshProfile()
                                    context.toast("Conta Project Nox sincronizada!")
                                }
                            },
                        ) {
                            Icon(Icons.Outlined.Sync, contentDescription = "Sincronizar", tint = inkSecondary)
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
                            "Cota antifraude: ${s.hourlyUsed}/${s.hourlyLimit} cap/h · ${s.dailyUsed}/${s.dailyLimit} cap/dia"
                        } else {
                            "XP pausado: ${s.xpReason.ifBlank { "indisponível" }}"
                        },
                        color = inkSecondary,
                        fontSize = 11.sp,
                    )
                    if (pendingSync > 0) {
                        Text(
                            text = "Fila offline: $pendingSync",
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
                        Text("Ranking", color = inkPrimary, fontSize = 12.sp, maxLines = 1)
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
                        Text("Sessões", color = inkPrimary, fontSize = 12.sp, maxLines = 1)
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
                        Text("Ver perfil no site", color = inkSecondary, fontSize = 12.sp)
                    }
                    TextButton(
                        onClick = {
                            scope.launch {
                                manager.logout()
                                context.toast("Desconectado do Project Nox.")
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
                            "Desconectar",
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
                    Text("Dispositivos conectados (${devices.size})")
                }
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (devices.isEmpty()) {
                        Text(
                            text = "Nenhuma sessão ativa encontrada ou carregando...",
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    } else {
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
                                            text = if (dev.isCurrent) "$cleanDevName · Este aparelho" else cleanDevName,
                                            fontWeight = FontWeight.SemiBold,
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                        Text(
                                            text = "${dev.clientKind} · ${dev.scopes.size} permissões",
                                            style = MaterialTheme.typography.bodySmall,
                                        )
                                    }
                                    TextButton(
                                        onClick = {
                                            scope.launch {
                                                val ok = manager.revokeRemoteSession(dev.id)
                                                if (ok) context.toast("Sessão encerrada.")
                                            }
                                        },
                                    ) {
                                        Text("Revogar", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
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
