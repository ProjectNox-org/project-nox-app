package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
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
import eu.kanade.tachiyomi.data.discord.DiscordCoverBackdropStyle
import eu.kanade.tachiyomi.data.discord.DiscordMediaType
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
        val snapshot by manager.state.collectAsState()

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
                    TextButton(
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
                                active = enabled,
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

        return listOf(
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
                        preference = preferences.showCover(),
                        title = stringResource(MR.strings.pref_discord_show_cover),
                        subtitle = stringResource(MR.strings.pref_discord_show_cover_summary),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showProgress(),
                        title = stringResource(MR.strings.pref_discord_show_progress),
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
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.showTitle(),
                        title = stringResource(MR.strings.pref_discord_show_title),
                    ),
                    Preference.PreferenceItem.SwitchPreference(
                        preference = preferences.hideNsfw(),
                        title = stringResource(MR.strings.pref_discord_hide_nsfw),
                        subtitle = stringResource(MR.strings.pref_discord_hide_nsfw_summary),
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
                    text = "@$username • ${if (active) "Conectado" else "Pausado"}",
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
                Text("Contas", style = MaterialTheme.typography.labelSmall, maxLines = 1, softWrap = false)
            }
            TextButton(
                onClick = onDisconnect,
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
            ) {
                Text(
                    "Sair",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error,
                    maxLines = 1,
                    softWrap = false,
                )
            }
        }
    }
}

@Composable
private fun DiscordPresencePreviewCard(
    snapshotActive: Boolean,
    connected: Boolean,
    mediaType: DiscordMediaType?,
    details: String,
    state: String,
    isPaused: Boolean,
    statusLine: String,
    enabled: Boolean,
    onSimulateManga: () -> Unit,
    onSimulateAnimePaused: () -> Unit,
    onSimulateNovel: () -> Unit,
) {
    Card(
        shape = RoundedCornerShape(12.dp),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)),
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = if (connected && enabled) {
                    "Atividade no Discord"
                } else {
                    "Prévia local (conta não conectada)"
                },
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold,
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(Color(0xFF141320)),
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
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = if (snapshotActive && details.isNotBlank()) details else "Project Nox",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                    Text(
                        text = when {
                            !enabled -> "Ative o Discord Rich Presence para exibir sua atividade."
                            !snapshotActive || state.isBlank() -> "Nenhuma atividade ativa no momento."
                            isPaused -> "$state (pausado)"
                            else -> state
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
            Text(
                text = statusLine,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                val chipPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp)
                OutlinedButton(
                    onClick = onSimulateManga,
                    modifier = Modifier.weight(1f),
                    contentPadding = chipPadding,
                ) {
                    Text(
                        "Mangá",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = onSimulateAnimePaused,
                    modifier = Modifier.weight(1f),
                    contentPadding = chipPadding,
                ) {
                    Text(
                        "Anime",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
                OutlinedButton(
                    onClick = onSimulateNovel,
                    modifier = Modifier.weight(1f),
                    contentPadding = chipPadding,
                ) {
                    Text(
                        "Novel %",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
