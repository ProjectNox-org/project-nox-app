package eu.kanade.presentation.more.settings.screen.data

import android.text.format.DateUtils
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.sync.SyncManager
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.pref_sync
import tachiyomi.i18n.pref_sync_enable
import tachiyomi.i18n.pref_sync_in_progress
import tachiyomi.i18n.pref_sync_last
import tachiyomi.i18n.pref_sync_never
import tachiyomi.i18n.pref_sync_now
import tachiyomi.i18n.pref_sync_on_app_start
import tachiyomi.i18n.pref_sync_on_chapter_read
import tachiyomi.i18n.pref_sync_provider_s3
import tachiyomi.i18n.pref_sync_provider_syncyomi
import tachiyomi.i18n.pref_sync_provider_webdav
import tachiyomi.i18n.pref_sync_s3_access_key
import tachiyomi.i18n.pref_sync_s3_bucket
import tachiyomi.i18n.pref_sync_s3_endpoint
import tachiyomi.i18n.pref_sync_s3_object
import tachiyomi.i18n.pref_sync_s3_region
import tachiyomi.i18n.pref_sync_s3_secret_key
import tachiyomi.i18n.pref_sync_syncyomi_host
import tachiyomi.i18n.pref_sync_syncyomi_token
import tachiyomi.i18n.pref_sync_webdav_folder
import tachiyomi.i18n.pref_sync_webdav_password
import tachiyomi.i18n.pref_sync_webdav_url
import tachiyomi.i18n.pref_sync_webdav_username
import tachiyomi.i18n.sync_complete
import tachiyomi.i18n.sync_failed
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.noxFilterChipColors
import tachiyomi.presentation.core.components.noxSwitchColors
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Library sync settings. Only WebDAV ships today; the provider value is stored the Komikku way so
 * Google Drive / SyncYomi can be added later without a migration.
 */
class SyncSettingsScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val preferences = remember { Injekt.get<SyncPreferences>() }
        val scope = rememberCoroutineScope()
        val context = androidx.compose.ui.platform.LocalContext.current

        var enabled by remember { mutableStateOf(preferences.isEnabled()) }
        var url by remember { mutableStateOf(preferences.webDavUrl().get()) }
        var folder by remember { mutableStateOf(preferences.webDavFolder().get()) }
        var username by remember { mutableStateOf(preferences.webDavUsername().get()) }
        var password by remember { mutableStateOf(preferences.webDavPassword().get()) }
        var syncOnStart by remember { mutableStateOf(preferences.syncOnAppStart().get()) }
        var syncOnRead by remember { mutableStateOf(preferences.syncOnChapterRead().get()) }
        var provider by remember {
            mutableStateOf(
                preferences.syncService().get().takeIf { it != SyncPreferences.SYNC_NONE }
                    ?: SyncPreferences.SYNC_WEBDAV,
            )
        }
        var s3Endpoint by remember { mutableStateOf(preferences.s3Endpoint().get()) }
        var s3Region by remember { mutableStateOf(preferences.s3Region().get()) }
        var s3Bucket by remember { mutableStateOf(preferences.s3Bucket().get()) }
        var s3AccessKey by remember { mutableStateOf(preferences.s3AccessKey().get()) }
        var s3SecretKey by remember { mutableStateOf(preferences.s3SecretKey().get()) }
        var s3Object by remember { mutableStateOf(preferences.s3ObjectKey().get()) }
        var yomiHost by remember { mutableStateOf(preferences.syncYomiHost().get()) }
        var yomiToken by remember { mutableStateOf(preferences.syncYomiToken().get()) }
        var status by remember { mutableStateOf<String?>(null) }
        var syncing by remember { mutableStateOf(false) }

        val lastSync = preferences.lastSyncTimestamp().get()
        val lastSyncText = if (lastSync == 0L) {
            stringResource(MR.strings.pref_sync_never)
        } else {
            DateUtils.getRelativeTimeSpanString(
                lastSync,
                System.currentTimeMillis(),
                DateUtils.MINUTE_IN_MILLIS,
            ).toString()
        }

        Scaffold(
            topBar = {
                AppBar(
                    title = stringResource(MR.strings.pref_sync),
                    navigateUp = { navigator.pop() },
                )
            },
        ) { padding ->
            Column(
                modifier = Modifier
                    .padding(padding)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(MR.strings.pref_sync_enable),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Switch(
                        checked = enabled,
                        onCheckedChange = {
                            enabled = it
                            preferences.syncService().set(if (it) provider else SyncPreferences.SYNC_NONE)
                        },
                        colors = noxSwitchColors(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    FilterChip(
                        selected = provider == SyncPreferences.SYNC_WEBDAV,
                        onClick = {
                            provider = SyncPreferences.SYNC_WEBDAV
                            if (enabled) preferences.syncService().set(SyncPreferences.SYNC_WEBDAV)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_provider_webdav)) },
                        colors = noxFilterChipColors(),
                    )
                    FilterChip(
                        selected = provider == SyncPreferences.SYNC_SYNCYOMI,
                        onClick = {
                            provider = SyncPreferences.SYNC_SYNCYOMI
                            if (enabled) preferences.syncService().set(SyncPreferences.SYNC_SYNCYOMI)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_provider_syncyomi)) },
                        colors = noxFilterChipColors(),
                    )
                    FilterChip(
                        selected = provider == SyncPreferences.SYNC_S3,
                        onClick = {
                            provider = SyncPreferences.SYNC_S3
                            if (enabled) preferences.syncService().set(SyncPreferences.SYNC_S3)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_provider_s3)) },
                        colors = noxFilterChipColors(),
                    )
                }

                if (provider == SyncPreferences.SYNC_SYNCYOMI) {
                    OutlinedTextField(
                        value = yomiHost,
                        onValueChange = {
                            yomiHost = it
                            preferences.syncYomiHost().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_syncyomi_host)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = yomiToken,
                        onValueChange = {
                            yomiToken = it
                            preferences.syncYomiToken().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_syncyomi_token)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (provider == SyncPreferences.SYNC_S3) {
                    OutlinedTextField(
                        value = s3Endpoint,
                        onValueChange = {
                            s3Endpoint = it
                            preferences.s3Endpoint().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_s3_endpoint)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = s3Bucket,
                        onValueChange = {
                            s3Bucket = it
                            preferences.s3Bucket().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_s3_bucket)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = s3Region,
                        onValueChange = {
                            s3Region = it
                            preferences.s3Region().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_s3_region)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = s3Object,
                        onValueChange = {
                            s3Object = it
                            preferences.s3ObjectKey().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_s3_object)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = s3AccessKey,
                        onValueChange = {
                            s3AccessKey = it
                            preferences.s3AccessKey().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_s3_access_key)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = s3SecretKey,
                        onValueChange = {
                            s3SecretKey = it
                            preferences.s3SecretKey().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_s3_secret_key)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (provider == SyncPreferences.SYNC_WEBDAV) {
                    val effectiveUrl = buildString {
                        append(preferences.webDavUrl().get().trim().trimEnd('/'))
                        val folder = preferences.webDavFolder().get().trim().trim('/')
                        if (folder.isNotEmpty()) append('/').append(folder)
                        append("/nox_sync.proto")
                    }
                    Text(
                        text = effectiveUrl,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                    OutlinedTextField(
                        value = url,
                        onValueChange = {
                            url = it
                            preferences.webDavUrl().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_webdav_url)) },
                        singleLine = true,
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri),
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = folder,
                        onValueChange = {
                            folder = it
                            preferences.webDavFolder().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_webdav_folder)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = username,
                        onValueChange = {
                            username = it
                            preferences.webDavUsername().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_webdav_username)) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                    OutlinedTextField(
                        value = password,
                        onValueChange = {
                            password = it
                            preferences.webDavPassword().set(it)
                        },
                        label = { Text(stringResource(MR.strings.pref_sync_webdav_password)) },
                        singleLine = true,
                        visualTransformation = PasswordVisualTransformation(),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(MR.strings.pref_sync_on_app_start),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Switch(
                        checked = syncOnStart,
                        onCheckedChange = {
                            syncOnStart = it
                            preferences.syncOnAppStart().set(it)
                        },
                        colors = noxSwitchColors(),
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(MR.strings.pref_sync_on_chapter_read),
                        style = MaterialTheme.typography.bodyLarge,
                    )
                    Switch(
                        checked = syncOnRead,
                        onCheckedChange = {
                            syncOnRead = it
                            preferences.syncOnChapterRead().set(it)
                        },
                        colors = noxSwitchColors(),
                    )
                }

                Text(
                    text = stringResource(MR.strings.pref_sync_last, lastSyncText),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )

                Button(
                    onClick = {
                        syncing = true
                        status = null
                        scope.launch {
                            val result = SyncManager(context).syncData()
                            syncing = false
                            status = result.fold(
                                onSuccess = { context.stringResource(MR.strings.sync_complete) },
                                onFailure = { it.message ?: context.stringResource(MR.strings.sync_failed) },
                            )
                        }
                    },
                    enabled = enabled && !syncing,
                    modifier = Modifier.fillMaxWidth(),
                ) {
                    Text(
                        text = if (syncing) {
                            stringResource(MR.strings.pref_sync_in_progress)
                        } else {
                            stringResource(MR.strings.pref_sync_now)
                        },
                    )
                }

                status?.let {
                    Text(text = it, style = MaterialTheme.typography.bodyMedium)
                }
            }
        }
    }
}
