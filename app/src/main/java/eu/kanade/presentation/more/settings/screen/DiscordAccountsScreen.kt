// Adapted from Komikku (commit 15610e67e4a13e20f104bc515923ddcdc6a92fdc).
package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import coil3.compose.AsyncImage
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.discord.DiscordAccount
import eu.kanade.tachiyomi.data.discord.DiscordAccountStore
import eu.kanade.tachiyomi.data.discord.DiscordRpcService
import eu.kanade.tachiyomi.ui.setting.discord.DiscordLoginScreen
import tachiyomi.domain.discord.DiscordPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_add
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.pref_discord_accounts_title
import tachiyomi.i18n.at.pref_discord_no_accounts
import tachiyomi.i18n.logout
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

object DiscordAccountsScreen : Screen() {

    @Suppress("unused")
    private fun readResolve(): Any = DiscordAccountsScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val preferences = remember { Injekt.get<DiscordPreferences>() }
        val accountsJson by preferences.discordAccountsJson().collectAsState()
        val accounts = remember(accountsJson) { DiscordAccountStore.getAccounts(preferences) }

        Scaffold(
            topBar = { scrollBehavior ->
                AppBar(
                    title = stringResource(ATMR.strings.pref_discord_accounts_title),
                    navigateUp = navigator::pop,
                    scrollBehavior = scrollBehavior,
                    actions = {
                        IconButton(onClick = { navigator.push(DiscordLoginScreen()) }) {
                            Icon(
                                imageVector = Icons.Default.Add,
                                contentDescription = stringResource(MR.strings.action_add),
                            )
                        }
                    },
                )
            },
        ) { paddingValues ->
            if (accounts.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(ATMR.strings.pref_discord_no_accounts),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
            } else {
                LazyColumn(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(paddingValues),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(16.dp),
                ) {
                    items(accounts, key = { it.id }) { account ->
                        DiscordAccountCard(
                            account = account,
                            onSelect = {
                                DiscordAccountStore.setActiveAccount(preferences, account.id)
                                if (preferences.enabled().get()) {
                                    DiscordRpcService.restart(context, preferences)
                                }
                            },
                            onRemove = {
                                val remaining = DiscordAccountStore.removeAccount(preferences, account.id)
                                if (remaining.isEmpty()) {
                                    preferences.enabled().set(false)
                                    DiscordRpcService.stop(context, delayMs = 0L)
                                } else if (preferences.enabled().get()) {
                                    DiscordRpcService.restart(context, preferences)
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun DiscordAccountCard(
    account: DiscordAccount,
    onSelect: () -> Unit,
    onRemove: () -> Unit,
) {
    Card(
        onClick = onSelect,
        colors = CardDefaults.cardColors(
            containerColor = if (account.isActive) {
                MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
            } else {
                MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
            },
        ),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            if (!account.avatarUrl.isNullOrBlank()) {
                AsyncImage(
                    model = account.avatarUrl,
                    contentDescription = account.displayLabel,
                    modifier = Modifier
                        .size(42.dp)
                        .clip(CircleShape),
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.AccountCircle,
                    contentDescription = account.displayLabel,
                    modifier = Modifier.size(42.dp),
                )
            }
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = account.displayLabel,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = FontWeight.SemiBold,
                )
                Text(
                    text = "@${account.username}",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (account.isActive) {
                Icon(
                    imageVector = Icons.Default.CheckCircle,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
            IconButton(onClick = onRemove) {
                Icon(
                    imageVector = Icons.Default.Delete,
                    contentDescription = stringResource(MR.strings.logout),
                    tint = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}
