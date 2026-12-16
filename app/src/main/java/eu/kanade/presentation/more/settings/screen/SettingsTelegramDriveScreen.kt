package eu.kanade.presentation.more.settings.screen

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ExtendedFloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.data.telegram.drive.TelegramDriveFile
import eu.kanade.tachiyomi.data.telegram.drive.TelegramDriveManager
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.pref_telegram_drive
import tachiyomi.i18n.telegram_drive_empty
import tachiyomi.i18n.telegram_drive_upload
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Telegram Drive: backs up Nox backups to the configured Telegram chat and restores them back.
 *
 * Files are ordinary Telegram documents tagged with [TelegramDriveFile.CAPTION_TAG].
 */
class SettingsTelegramDriveScreen : Screen() {

    @OptIn(ExperimentalMaterial3Api::class)
    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val manager = remember { Injekt.get<TelegramDriveManager>() }
        val scope = rememberCoroutineScope()
        val snackbarHostState = remember { SnackbarHostState() }

        var files by remember { mutableStateOf<List<TelegramDriveFile>>(emptyList()) }
        var loading by remember { mutableStateOf(true) }
        var pendingDownload by remember { mutableStateOf<TelegramDriveFile?>(null) }
        val transfers by manager.transfers.collectAsState()

        val uploadLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.OpenDocument(),
        ) { uri ->
            uri?.let { manager.upload(it) }
        }

        val downloadLauncher = rememberLauncherForActivityResult(
            ActivityResultContracts.CreateDocument("application/octet-stream"),
        ) { uri ->
            val file = pendingDownload
            pendingDownload = null
            if (uri != null && file != null) {
                manager.download(file, uri)
            }
        }

        LaunchedEffect(Unit) {
            files = runCatching { manager.cachedFiles() }.getOrDefault(emptyList())
            loading = false
            runCatching { manager.refresh() }
                .onSuccess { files = it }
                .onFailure {
                    snackbarHostState.showSnackbar(it.message ?: "Falha ao ler o Telegram Drive")
                }
        }

        Scaffold(
            topBar = {
                AppBar(
                    titleContent = { AppBarTitle(stringResource(MR.strings.pref_telegram_drive)) },
                    navigateUp = { navigator.pop() },
                    actions = {
                        IconButton(
                            onClick = {
                                scope.launch {
                                    loading = true
                                    runCatching { manager.refresh() }
                                        .onSuccess { files = it }
                                        .onFailure {
                                            snackbarHostState.showSnackbar(it.message ?: "Falha ao sincronizar")
                                        }
                                    loading = false
                                }
                            },
                            enabled = !loading,
                        ) {
                            if (loading) {
                                CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.dp)
                            } else {
                                Icon(Icons.Outlined.Refresh, contentDescription = null)
                            }
                        }
                    },
                )
            },
            floatingActionButton = {
                ExtendedFloatingActionButton(
                    onClick = { uploadLauncher.launch(arrayOf("*/*")) },
                    icon = { Icon(Icons.Outlined.CloudUpload, contentDescription = null) },
                    text = { Text(stringResource(MR.strings.telegram_drive_upload)) },
                )
            },
            snackbarHost = { SnackbarHost(snackbarHostState) },
        ) { padding ->
            if (files.isEmpty() && !loading) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(padding),
                    verticalArrangement = Arrangement.Center,
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Text(
                        text = stringResource(MR.strings.telegram_drive_empty),
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                return@Scaffold
            }

            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(padding),
                contentPadding = PaddingValues(vertical = 8.dp),
            ) {
                items(files, key = { it.messageId }) { file ->
                    val transfer = transfers[file.name]
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = file.name,
                                style = MaterialTheme.typography.bodyLarge,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            Text(
                                text = formatSize(file.size),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                            if (transfer != null) {
                                Spacer(Modifier.size(4.dp))
                                LinearProgressIndicator(
                                    progress = { transfer.progress },
                                    modifier = Modifier.fillMaxWidth(),
                                )
                            }
                        }
                        IconButton(
                            onClick = {
                                pendingDownload = file
                                downloadLauncher.launch(file.name)
                            },
                        ) {
                            Icon(Icons.Outlined.Download, contentDescription = null)
                        }
                        IconButton(
                            onClick = { manager.delete(listOf(file)) },
                        ) {
                            Icon(Icons.Outlined.Delete, contentDescription = null)
                        }
                    }
                }
            }
        }
    }

    private fun formatSize(bytes: Long): String = when {
        bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1_000_000_000.0)
        bytes >= 1_000_000 -> "%.1f MB".format(bytes / 1_000_000.0)
        bytes >= 1_000 -> "%.0f KB".format(bytes / 1_000.0)
        else -> "$bytes B"
    }
}
