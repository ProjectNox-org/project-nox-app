package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.PlayCircleOutline
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import eu.kanade.presentation.more.settings.Preference
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.discord.DiscordAccountStore
import eu.kanade.tachiyomi.data.discord.DiscordContentMetadata
import eu.kanade.tachiyomi.data.discord.DiscordCoverBackdropStyle
import eu.kanade.tachiyomi.data.discord.DiscordMediaType
import eu.kanade.tachiyomi.data.discord.DiscordNsfwProtectionMode
import eu.kanade.tachiyomi.data.discord.DiscordPresenceStyle
import eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager
import eu.kanade.tachiyomi.data.discord.DiscordRpcService
import eu.kanade.tachiyomi.ui.setting.discord.DiscordLoginScreen
import kotlinx.collections.immutable.persistentListOf
import kotlinx.collections.immutable.persistentMapOf
import tachiyomi.domain.discord.DiscordPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.action_reset
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.pref_discord_account_group
import tachiyomi.i18n.at.pref_discord_advanced_group
import tachiyomi.i18n.at.pref_discord_connect_btn
import tachiyomi.i18n.at.pref_discord_connect_summary
import tachiyomi.i18n.at.pref_discord_cover_backdrop_blur
import tachiyomi.i18n.at.pref_discord_cover_backdrop_dark
import tachiyomi.i18n.at.pref_discord_cover_backdrop_title
import tachiyomi.i18n.at.pref_discord_custom_message
import tachiyomi.i18n.at.pref_discord_custom_message_summary
import tachiyomi.i18n.at.pref_discord_disconnect
import tachiyomi.i18n.at.pref_discord_preview_title
import tachiyomi.i18n.at.pref_discord_show_navigation
import tachiyomi.i18n.at.pref_discord_show_navigation_summary
import tachiyomi.i18n.at.pref_discord_show_timestamp
import tachiyomi.i18n.at.pref_discord_show_timestamp_summary
import tachiyomi.i18n.at.pref_discord_status
import tachiyomi.i18n.at.pref_discord_status_dnd
import tachiyomi.i18n.at.pref_discord_status_idle
import tachiyomi.i18n.at.pref_discord_status_online
import tachiyomi.i18n.at.pref_discord_switch_account
import tachiyomi.i18n.pref_category_discord
import tachiyomi.i18n.pref_discord_enabled
import tachiyomi.i18n.pref_discord_enabled_summary
import tachiyomi.i18n.pref_discord_freeze_pause
import tachiyomi.i18n.pref_discord_freeze_pause_summary
import tachiyomi.i18n.pref_discord_hide_incognito
import tachiyomi.i18n.pref_discord_hide_nsfw
import tachiyomi.i18n.pref_discord_hide_nsfw_summary
import tachiyomi.i18n.pref_discord_media_group
import tachiyomi.i18n.pref_discord_privacy_group
import tachiyomi.i18n.pref_discord_show_anime
import tachiyomi.i18n.pref_discord_show_cover
import tachiyomi.i18n.pref_discord_show_cover_summary
import tachiyomi.i18n.pref_discord_show_manga
import tachiyomi.i18n.pref_discord_show_novel
import tachiyomi.i18n.pref_discord_show_progress
import tachiyomi.i18n.pref_discord_show_title
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.presentation.core.util.collectAsState as prefCollectAsState
import tachiyomi.i18n.discord_accounts_btn
import tachiyomi.i18n.discord_action_connect
import tachiyomi.i18n.discord_action_manage
import tachiyomi.i18n.discord_badge_active
import tachiyomi.i18n.discord_badge_disabled
import tachiyomi.i18n.discord_badge_preview
import tachiyomi.i18n.discord_card_connected_subtitle
import tachiyomi.i18n.discord_card_disconnected_subtitle
import tachiyomi.i18n.discord_logout_btn
import tachiyomi.i18n.discord_nox_card_group
import tachiyomi.i18n.discord_nsfw_cover_only
import tachiyomi.i18n.discord_nsfw_generic_safe
import tachiyomi.i18n.discord_nsfw_hide_all
import tachiyomi.i18n.discord_nsfw_mode_badge
import tachiyomi.i18n.discord_nsfw_off
import tachiyomi.i18n.discord_nsfw_shield_active
import tachiyomi.i18n.discord_nsfw_shield_title
import tachiyomi.i18n.discord_preview_enable_hint
import tachiyomi.i18n.discord_preview_local
import tachiyomi.i18n.discord_preview_no_activity
import tachiyomi.i18n.discord_preview_paused_suffix
import tachiyomi.i18n.discord_preview_shielded_desc
import tachiyomi.i18n.discord_preview_shielded_title
import tachiyomi.i18n.discord_status_connected
import tachiyomi.i18n.discord_status_paused
import tachiyomi.i18n.discord_style_compact
import tachiyomi.i18n.discord_style_minimal
import tachiyomi.i18n.discord_style_signature
import tachiyomi.i18n.discord_test_nsfw
import tachiyomi.i18n.discord_visual_style
import tachiyomi.i18n.label_anime
import tachiyomi.i18n.media_type_manga
import tachiyomi.i18n.media_type_novel_percent

object SettingsDiscordScreen : SearchableSettings {

    @Suppress("unused")
    private fun readResolve(): Any = SettingsDiscordScreen

    @ReadOnlyComposable
    @Composable
    override fun getTitleRes() = MR.strings.pref_category_discord

    @Composable
    override fun getPreferences(): List<Preference> {
        val preferences = remember { Injekt.get<DiscordPreferences>() }
        val manager = remember { Injekt.get<DiscordRichPresenceManager>() }
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current

        val enabled by preferences.enabled().prefCollectAsState()
        val accountsJson by preferences.discordAccountsJson().prefCollectAsState()
        val activeAccount = remember(accountsJson) { DiscordAccountStore.getActiveAccount(preferences) }
        val customMessagePref = preferences.discordCustomMessage()
        val customMessage by customMessagePref.prefCollectAsState()
        val appIdPref = preferences.applicationId()
        val configuredAppId by appIdPref.prefCollectAsState()
        val officialAppId = remember(configuredAppId) {
            eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.resolveApplicationId(configuredAppId)
        }
        val sdkDiag = remember(context, officialAppId) {
            eu.kanade.tachiyomi.data.discord.DiscordSocialSdkBridge.diagnose(context, officialAppId)
        }
        var oauthPending by remember {
            mutableStateOf(eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.pendingSession != null)
        }
        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                    oauthPending = eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.pendingSession != null
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        val snapshot by manager.state.collectAsState()
        val liveRpc by DiscordRpcService.liveStatus.collectAsState()

        var showAppIdDialog by rememberSaveable { mutableStateOf(false) }
        var tempAppId by rememberSaveable(configuredAppId) { mutableStateOf(configuredAppId) }
        if (showAppIdDialog) {
            AlertDialog(
                onDismissRequest = {
                    showAppIdDialog = false
                    tempAppId = configuredAppId
                },
                title = { Text("Application ID oficial do Discord") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = tempAppId,
                            onValueChange = { tempAppId = it.filter { ch -> ch.isDigit() } },
                            label = { Text("17 a 22 dígitos (Developer Portal)") },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        Text(
                            text = "Necessário para OAuth2 PKCE oficial (nox-discord://oauth/callback) e Discord Social SDK (discord_partner_sdk.aar).",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        TextButton(
                            onClick = {
                                appIdPref.delete()
                                tempAppId = ""
                                showAppIdDialog = false
                            },
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text(stringResource(MR.strings.action_reset))
                        }
                    }
                },
                confirmButton = {
                    androidx.compose.material3.Button(
                        onClick = {
                            val clean = tempAppId.trim()
                            if (clean.isEmpty() || eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.isValidApplicationId(clean)) {
                                appIdPref.set(clean)
                                showAppIdDialog = false
                            } else {
                                android.widget.Toast.makeText(
                                    context,
                                    "Informe um Application ID numérico válido (17–22 dígitos).",
                                    android.widget.Toast.LENGTH_SHORT,
                                ).show()
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.action_ok))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            showAppIdDialog = false
                            tempAppId = configuredAppId
                        },
                    ) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        var showCustomMessageDialog by rememberSaveable { mutableStateOf(false) }
        var tempMessage by rememberSaveable(customMessage) { mutableStateOf(customMessage) }
        if (showCustomMessageDialog) {
            AlertDialog(
                onDismissRequest = {
                    showCustomMessageDialog = false
                    tempMessage = customMessage
                },
                title = { Text(stringResource(ATMR.strings.pref_discord_custom_message)) },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = tempMessage,
                            onValueChange = { tempMessage = it },
                            label = { Text(stringResource(ATMR.strings.pref_discord_custom_message_summary)) },
                            singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                        )
                        TextButton(
                            onClick = {
                                customMessagePref.delete()
                                tempMessage = ""
                                if (enabled) DiscordRpcService.restart(context, preferences)
                                showCustomMessageDialog = false
                            },
                            modifier = Modifier.align(Alignment.End),
                        ) {
                            Text(stringResource(MR.strings.action_reset))
                        }
                    }
                },
                confirmButton = {
                    androidx.compose.material3.Button(
                        onClick = {
                            customMessagePref.set(tempMessage.trim())
                            if (enabled) DiscordRpcService.restart(context, preferences)
                            showCustomMessageDialog = false
                        },
                    ) {
                        Text(stringResource(MR.strings.action_ok))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            showCustomMessageDialog = false
                            tempMessage = customMessage
                        },
                    ) {
                        Text(stringResource(MR.strings.action_cancel))
                    }
                },
            )
        }

        val accountItems = buildList<Preference.PreferenceItem<out Any, out Any>> {
            if (activeAccount == null) {
                if (officialAppId.isNotBlank()) {
                    add(
                        Preference.PreferenceItem.TextPreference(
                            title = "Autorizar via OAuth2 PKCE (oficial)",
                            subtitle = if (oauthPending) {
                                "Aguardando autorização no navegador (nox-discord://oauth/callback)..."
                            } else {
                                "Fluxo oficial sem senha ou token pessoal (App ID $officialAppId)"
                            },
                            onClick = {
                                runCatching {
                                    eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.launchOAuthFlow(context, officialAppId)
                                    oauthPending = true
                                    android.widget.Toast.makeText(
                                        context,
                                        "Autorize o Project Nox no navegador oficial do Discord.",
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                }.onFailure { err ->
                                    oauthPending = eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.pendingSession != null
                                    android.widget.Toast.makeText(
                                        context,
                                        err.message ?: "Falha ao abrir autorização OAuth2.",
                                        android.widget.Toast.LENGTH_SHORT,
                                    ).show()
                                }
                            },
                        ),
                    )
                }
                add(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(ATMR.strings.pref_discord_connect_btn),
                        subtitle = stringResource(ATMR.strings.pref_discord_connect_summary),
                        onClick = { navigator.push(DiscordLoginScreen()) },
                    ),
                )
            } else {
                add(
                    Preference.PreferenceItem.CustomPreference(
                        title = activeAccount.displayLabel,
                        content = {
                            DiscordConnectedAccountCard(
                                displayName = activeAccount.displayLabel,
                                username = activeAccount.username,
                                avatarUrl = activeAccount.avatarUrl,
                                active = enabled && liveRpc.gatewayStatus == eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.READY,
                                onManageAccounts = { navigator.push(DiscordAccountsScreen) },
                                onDisconnect = {
                                    DiscordAccountStore.disconnectAll(preferences)
                                    manager.clearPresence()
                                    DiscordRpcService.stop(context, delayMs = 0L)
                                },
                            )
                        },
                    ),
                )
                add(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(ATMR.strings.pref_discord_switch_account),
                        onClick = { navigator.push(DiscordAccountsScreen) },
                    ),
                )
                add(
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(ATMR.strings.pref_discord_disconnect),
                        onClick = {
                            DiscordAccountStore.disconnectAll(preferences)
                            manager.clearPresence()
                            DiscordRpcService.stop(context, delayMs = 0L)
                        },
                    ),
                )
            }
        }

        val nsfwModeRaw by preferences.nsfwProtectionMode().prefCollectAsState()

        return listOf(
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(MR.strings.discord_nox_card_group),
            ) {
                NoxExclusiveHeroCard(
                    icon = Icons.Outlined.Shield,
                    title = stringResource(MR.strings.pref_category_discord),
                    subtitle = if (activeAccount != null) {
                        val gwLabel = when (liveRpc.gatewayStatus) {
                            eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.READY ->
                                if (liveRpc.lastPublishedAtMs > 0L) "Atividade publicada" else "Conectado"
                            eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.CONNECTING -> "Conectando..."
                            eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.RECONNECTING -> "Reconectando..."
                            eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.AUTH_REJECTED -> "Erro de autenticação (${liveRpc.lastError ?: "4004"})"
                            eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.ERROR -> "Discord indisponível (${liveRpc.lastError ?: "erro"})"
                            eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.DISCONNECTED -> "Desconectado"
                        }
                        "${stringResource(MR.strings.discord_card_connected_subtitle, activeAccount.username)} · $gwLabel"
                    } else if (oauthPending) {
                        "Aguardando autorização OAuth2 no navegador..."
                    } else {
                        "${stringResource(MR.strings.discord_card_disconnected_subtitle)} · ${sdkDiag.summaryPtBr}"
                    },
                    badgeText = when {
                        oauthPending && activeAccount == null -> "AGUARDANDO"
                        enabled && activeAccount != null && liveRpc.gatewayStatus == eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.READY ->
                            if (liveRpc.lastPublishedAtMs > 0L) "PUBLICADA" else stringResource(MR.strings.discord_badge_active)
                        enabled && activeAccount != null && liveRpc.gatewayStatus == eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.AUTH_REJECTED ->
                            "RECONECTAR"
                        enabled && activeAccount != null && liveRpc.gatewayStatus == eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.RECONNECTING ->
                            "RECONECTANDO"
                        enabled && activeAccount != null && liveRpc.gatewayStatus == eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.CONNECTING ->
                            "CONECTANDO"
                        enabled && activeAccount != null && liveRpc.gatewayStatus == eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.ERROR ->
                            "INDISPONÍVEL"
                        enabled && activeAccount != null ->
                            "DESCONECTADO"
                        enabled -> stringResource(MR.strings.discord_badge_preview)
                        else -> stringResource(MR.strings.discord_badge_disabled)
                    },
                    badgeActive = (oauthPending && activeAccount == null) ||
                        (
                            enabled &&
                                liveRpc.gatewayStatus != eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.AUTH_REJECTED &&
                                liveRpc.gatewayStatus != eu.kanade.tachiyomi.data.discord.DiscordGatewayStatus.ERROR
                            ),
                    primaryActionLabel = if (activeAccount == null) {
                        stringResource(MR.strings.discord_action_connect)
                    } else {
                        stringResource(MR.strings.discord_action_manage)
                    },
                    onPrimaryAction = {
                        if (activeAccount == null) {
                            navigator.push(DiscordLoginScreen())
                        } else {
                            navigator.push(DiscordAccountsScreen)
                        }
                    },
                    onOpenTutorial = {
                        navigator.push(NoxExclusiveTutorialScreen(NoxExclusiveTutorialTopic.DISCORD))
                    },
                )
            },
            Preference.PreferenceItem.SwitchPreference(
                preference = preferences.enabled(),
                title = stringResource(MR.strings.pref_discord_enabled),
                subtitle = stringResource(MR.strings.pref_discord_enabled_summary),
                onValueChanged = { newValue ->
                    if (newValue) {
                        if (DiscordAccountStore.getActiveToken(preferences).isNotBlank()) {
                            DiscordRpcService.start(context, preferences)
                        }
                    } else {
                        manager.clearPresence()
                        DiscordRpcService.stop(context, delayMs = 0L)
                    }
                    true
                },
            ),
            Preference.PreferenceItem.ListPreference(
                preference = preferences.discordStatus(),
                title = stringResource(ATMR.strings.pref_discord_status),
                entries = persistentMapOf(
                    1 to stringResource(ATMR.strings.pref_discord_status_online),
                    0 to stringResource(ATMR.strings.pref_discord_status_idle),
                    -1 to stringResource(ATMR.strings.pref_discord_status_dnd),
                ),
                enabled = enabled && activeAccount != null,
                onValueChanged = {
                    if (enabled && activeAccount != null) {
                        DiscordRpcService.restart(context, preferences)
                    }
                    true
                },
            ),
            Preference.PreferenceGroup(
                title = stringResource(ATMR.strings.pref_discord_account_group),
                preferenceItems = persistentListOf(*accountItems.toTypedArray()),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_discord_media_group),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = preferences.presenceStyle(),
                        title = stringResource(MR.strings.discord_visual_style),
                        entries = persistentMapOf(
                            DiscordPresenceStyle.NOX_SIGNATURE.name to stringResource(MR.strings.discord_style_signature),
                            DiscordPresenceStyle.COMPACT.name to stringResource(MR.strings.discord_style_compact),
                            DiscordPresenceStyle.MINIMAL.name to stringResource(MR.strings.discord_style_minimal),
                        ),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showAppNavigation(),
                        title = stringResource(ATMR.strings.pref_discord_show_navigation),
                        subtitle = stringResource(ATMR.strings.pref_discord_show_navigation_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showManga(),
                        title = stringResource(MR.strings.pref_discord_show_manga),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showAnime(),
                        title = stringResource(MR.strings.pref_discord_show_anime),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showNovel(),
                        title = stringResource(MR.strings.pref_discord_show_novel),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showStreaming(),
                        title = "Mostrar reprodução de Streaming",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showCover(),
                        title = stringResource(MR.strings.pref_discord_show_cover),
                        subtitle = stringResource(MR.strings.pref_discord_show_cover_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showProgress(),
                        title = stringResource(MR.strings.pref_discord_show_progress),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.useChapterTitles(),
                        title = "Usar título completo do capítulo",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showButtons(),
                        title = "Exibir botões do Project Nox",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showSource(),
                        title = "Exibir nome da fonte",
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showTimestamp(),
                        title = stringResource(ATMR.strings.pref_discord_show_timestamp),
                        subtitle = stringResource(ATMR.strings.pref_discord_show_timestamp_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.freezeTimerOnPause(),
                        title = stringResource(MR.strings.pref_discord_freeze_pause),
                        subtitle = stringResource(MR.strings.pref_discord_freeze_pause_summary),
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(ATMR.strings.pref_discord_custom_message),
                        subtitle = customMessage.ifBlank {
                            stringResource(ATMR.strings.pref_discord_custom_message_summary)
                        },
                        onClick = { showCustomMessageDialog = true },
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(MR.strings.pref_discord_privacy_group),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.ListPreference(
                        preference = preferences.nsfwProtectionMode(),
                        title = stringResource(MR.strings.discord_nsfw_shield_title),
                        entries = persistentMapOf(
                            DiscordNsfwProtectionMode.HIDE_COMPLETELY.name to stringResource(MR.strings.discord_nsfw_hide_all),
                            DiscordNsfwProtectionMode.GENERIC_SAFE.name to stringResource(MR.strings.discord_nsfw_generic_safe),
                            DiscordNsfwProtectionMode.SAFE_COVER_ONLY.name to stringResource(MR.strings.discord_nsfw_cover_only),
                            DiscordNsfwProtectionMode.OFF.name to stringResource(MR.strings.discord_nsfw_off),
                        ),
                        onValueChanged = { newMode ->
                            preferences.hideNsfw().set(newMode != DiscordNsfwProtectionMode.OFF.name)
                            true
                        },
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showTitle(),
                        title = stringResource(MR.strings.pref_discord_show_title),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.hideInIncognito(),
                        title = stringResource(MR.strings.pref_discord_hide_incognito),
                    ),
                ),
            ),
            Preference.PreferenceGroup(
                title = stringResource(ATMR.strings.pref_discord_advanced_group),
                preferenceItems = persistentListOf(
                    Preference.PreferenceItem.TextPreference(
                        title = "Application ID oficial (OAuth2 / Social SDK)",
                        subtitle = if (officialAppId.isNotBlank()) {
                            "Configurado: $officialAppId · ${sdkDiag.summaryPtBr}"
                        } else {
                            "Não configurado · ${sdkDiag.summaryPtBr}"
                        },
                        onClick = { showAppIdDialog = true },
                    ),
                    Preference.PreferenceItem.ListPreference(
                        preference = preferences.coverBackdropStyle(),
                        title = stringResource(ATMR.strings.pref_discord_cover_backdrop_title),
                        entries = persistentMapOf(
                            DiscordCoverBackdropStyle.AMBIENT_BLUR.name to
                                stringResource(ATMR.strings.pref_discord_cover_backdrop_blur),
                            DiscordCoverBackdropStyle.NEUTRAL_DARK.name to
                                stringResource(ATMR.strings.pref_discord_cover_backdrop_dark),
                        ),
                    ),
                    Preference.PreferenceItem.TextPreference(
                        title = stringResource(MR.strings.action_reset),
                        subtitle = "Restaurar todas as preferências do Discord para o padrão",
                        onClick = {
                            preferences.enabled().delete()
                            preferences.discordStatus().delete()
                            preferences.discordCustomMessage().delete()
                            preferences.useChapterTitles().delete()
                            preferences.showManga().delete()
                            preferences.showAnime().delete()
                            preferences.showNovel().delete()
                            preferences.showStreaming().delete()
                            preferences.showAppNavigation().delete()
                            preferences.showTitle().delete()
                            preferences.showProgress().delete()
                            preferences.showCover().delete()
                            preferences.showTimestamp().delete()
                            preferences.showButtons().delete()
                            preferences.showSource().delete()
                            preferences.hideNsfw().delete()
                            preferences.nsfwProtectionMode().delete()
                            preferences.nsfwWorkOverridesJson().delete()
                            preferences.presenceStyle().delete()
                            preferences.hideInIncognito().delete()
                            preferences.freezeTimerOnPause().delete()
                            preferences.coverBackdropStyle().delete()
                            manager.clearPresence()
                            DiscordRpcService.stop(context, delayMs = 0L)
                            android.widget.Toast.makeText(
                                context,
                                "Configurações do Discord restauradas para o padrão.",
                                android.widget.Toast.LENGTH_SHORT,
                            ).show()
                        },
                    ),
                ),
            ),
            Preference.PreferenceItem.CustomPreference(
                title = stringResource(ATMR.strings.pref_discord_preview_title),
                content = {
                    DiscordPresencePreviewCard(
                        snapshotActive = snapshot.active,
                        connected = activeAccount != null,
                        mediaType = snapshot.mediaType,
                        details = snapshot.details,
                        state = snapshot.state,
                        isPaused = snapshot.isPaused,
                        progressPercent = snapshot.progressPercent,
                        suppressedReason = snapshot.suppressedReason,
                        nsfwModeLabel = nsfwModeRaw,
                        statusLine = snapshot.dispatchStatus,
                        enabled = enabled,
                        onSimulateManga = {
                            manager.updateMangaPresence(
                                title = "Frieren: Beyond Journey's End",
                                chapterName = "Cap. 128",
                                currentPage = 14,
                                totalPages = 22,
                                coverUrl = null,
                            )
                        },
                        onSimulateAnimePaused = {
                            manager.updateAnimePresence(
                                title = "Sousou no Frieren",
                                episodeLabel = "Ep. 28",
                                positionMs = 14 * 60_000L + 22_000L,
                                durationMs = 24 * 60_000L,
                                isPaused = true,
                                coverUrl = null,
                            )
                        },
                        onSimulateNovel = {
                            manager.updateNovelPresence(
                                title = "Omniscient Reader's Viewpoint",
                                chapterName = "Cap. 214",
                                progressPercent = 64.2f,
                                coverUrl = null,
                            )
                        },
                        onSimulateNsfw = {
                            manager.updateMangaPresence(
                                title = "Obra Adulta Exemplo [18+]",
                                chapterName = "Cap. 5",
                                currentPage = 3,
                                totalPages = 20,
                                coverUrl = "https://example.com/private.jpg",
                                isNsfw = true,
                                metadata = DiscordContentMetadata(
                                    title = "Obra Adulta Exemplo [18+]",
                                    genres = listOf("Hentai", "Adult"),
                                    explicitFlag = true,
                                ),
                            )
                        },
                    )
                },
            ),
        )
    }
}

@Composable
private fun DiscordConnectedAccountCard(
    displayName: String,
    username: String,
    avatarUrl: String?,
    active: Boolean,
    onManageAccounts: () -> Unit,
    onDisconnect: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!avatarUrl.isNullOrBlank()) {
                AsyncImage(
                    model = avatarUrl,
                    contentDescription = displayName,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape),
                )
            } else {
                Image(
                    painter = painterResource(id = R.drawable.ic_nox_logo_transparent),
                    contentDescription = displayName,
                    modifier = Modifier
                        .size(44.dp)
                        .clip(CircleShape),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = displayName,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    text = "@$username • ${stringResource(if (active) MR.strings.discord_status_connected else MR.strings.discord_status_paused)}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            OutlinedButton(
                onClick = onManageAccounts,
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
            ) {
                Text(stringResource(MR.strings.discord_accounts_btn), style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
            }
            TextButton(
                onClick = onDisconnect,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(stringResource(MR.strings.discord_logout_btn), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error, maxLines = 1, softWrap = false)
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun DiscordPresencePreviewCard(
    snapshotActive: Boolean,
    connected: Boolean,
    mediaType: DiscordMediaType?,
    details: String,
    state: String,
    isPaused: Boolean,
    progressPercent: Float?,
    suppressedReason: String?,
    nsfwModeLabel: String,
    statusLine: String,
    enabled: Boolean,
    onSimulateManga: () -> Unit,
    onSimulateAnimePaused: () -> Unit,
    onSimulateNovel: () -> Unit,
    onSimulateNsfw: () -> Unit,
) {
    val isShielded = suppressedReason == "nsfw_hidden"
    Card(
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainerHigh),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(
                    text = if (connected && enabled) {
                        "Project Nox • Discord"
                    } else {
                        stringResource(MR.strings.discord_preview_local)
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = if (isShielded) Color(0xFF2E7D32).copy(alpha = 0.25f) else Color(0xFF6B4EFF).copy(alpha = 0.25f),
                ) {
                    Text(
                        text = if (isShielded) {
                            stringResource(MR.strings.discord_nsfw_shield_active)
                        } else {
                            stringResource(MR.strings.discord_nsfw_mode_badge, nsfwModeLabel)
                        },
                        style = MaterialTheme.typography.labelSmall,
                        color = if (isShielded) Color(0xFF81C784) else Color(0xFFB39DDB),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
                    )
                }
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(Color(0xFF211C33)),
                    contentAlignment = Alignment.Center,
                ) {
                    when (mediaType) {
                        DiscordMediaType.ANIME -> Icon(
                            imageVector = Icons.Outlined.PlayCircleOutline,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(28.dp),
                        )
                        DiscordMediaType.MANGA -> Icon(
                            imageVector = Icons.Outlined.AutoStories,
                            contentDescription = null,
                            tint = Color.White,
                            modifier = Modifier.size(28.dp),
                        )
                        else -> Image(
                            painter = painterResource(id = R.drawable.ic_nox_logo_transparent),
                            contentDescription = "Project Nox",
                            modifier = Modifier.size(40.dp),
                        )
                    }
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = when {
                            isShielded -> stringResource(MR.strings.discord_preview_shielded_title)
                            snapshotActive && details.isNotBlank() -> details
                            else -> "Project Nox"
                        },
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        color = Color.White,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = when {
                            !enabled -> stringResource(MR.strings.discord_preview_enable_hint)
                            isShielded -> stringResource(MR.strings.discord_preview_shielded_desc)
                            !snapshotActive || state.isBlank() -> stringResource(MR.strings.discord_preview_no_activity)
                            isPaused -> stringResource(MR.strings.discord_preview_paused_suffix, state)
                            else -> state
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = Color(0xFFC4BFE0),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            if (snapshotActive && progressPercent != null) {
                LinearProgressIndicator(
                    progress = { (progressPercent / 100f).coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth(),
                    color = Color(0xFF8C73FF),
                    trackColor = Color(0xFF2B2444),
                )
            }
            Text(
                text = statusLine,
                style = MaterialTheme.typography.labelSmall,
                color = Color(0xFF9F98BF),
            )
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val chipPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                OutlinedButton(onClick = onSimulateManga, contentPadding = chipPadding) {
                    Text(stringResource(MR.strings.media_type_manga), style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
                OutlinedButton(onClick = onSimulateAnimePaused, contentPadding = chipPadding) {
                    Text(stringResource(MR.strings.label_anime), style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
                OutlinedButton(onClick = onSimulateNovel, contentPadding = chipPadding) {
                    Text(stringResource(MR.strings.media_type_novel_percent), style = MaterialTheme.typography.labelSmall, color = Color.White)
                }
                OutlinedButton(onClick = onSimulateNsfw, contentPadding = chipPadding) {
                    Text(stringResource(MR.strings.discord_test_nsfw), style = MaterialTheme.typography.labelSmall, color = Color(0xFFFFB74D))
                }
            }
        }
    }
}
