package eu.kanade.tachiyomi.ui.reader

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.theme.TachiyomiTheme
import eu.kanade.tachiyomi.ui.main.MainActivity
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import tachiyomi.core.common.Constants
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.doc_action_add_library
import tachiyomi.i18n.doc_action_read_now
import tachiyomi.i18n.doc_comic_epub_notice
import tachiyomi.i18n.doc_importing
import tachiyomi.i18n.doc_open_title
import tachiyomi.i18n.loading
import tachiyomi.presentation.core.i18n.stringResource

/**
 * Handles external `ACTION_VIEW` intents for `.pdf` and `.epub` files from Android file managers
 * and third-party apps, offering a safe choice between reading immediately ("Read now") or
 * copying cleanly into Nox's Local Library ("Add to local library").
 */
class LocalDocumentActivity : ComponentActivity() {

    private var activeIntentState by mutableStateOf<Intent?>(null)

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        grantUriReadIfPresent(intent)
        activeIntentState = intent
    }

    private fun grantUriReadIfPresent(intent: Intent?) {
        val uri = intent?.data ?: return
        val takeFlags = intent.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION
        if (takeFlags != 0) {
            runCatching { contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION) }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        if (intent?.data == null) {
            finish()
            return
        }

        grantUriReadIfPresent(intent)
        activeIntentState = intent

        setContent {
            TachiyomiTheme {
                val currentIntent = activeIntentState ?: intent
                val uri: Uri? = currentIntent?.data
                val mimeType = currentIntent?.type
                val scope = rememberCoroutineScope()
                var inspected by remember(uri) { mutableStateOf<InspectedDocument?>(null) }
                var isImporting by remember(uri) { mutableStateOf(false) }

                LaunchedEffect(uri, mimeType) {
                    inspected = if (uri != null) {
                        LocalDocumentImporter.inspectDocument(this@LocalDocumentActivity, uri, mimeType)
                    } else {
                        null
                    }
                }

                val doc = inspected
                AlertDialog(
                    onDismissRequest = { if (!isImporting) finish() },
                    title = {
                        Text(
                            text = doc?.title ?: stringResource(MR.strings.doc_open_title),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis,
                            fontWeight = FontWeight.SemiBold,
                        )
                    },
                    text = {
                        when {
                            doc == null -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    CircularProgressIndicator()
                                    Text(stringResource(MR.strings.loading))
                                }
                            }
                            isImporting -> {
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(vertical = 12.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                                ) {
                                    CircularProgressIndicator()
                                    Text(stringResource(MR.strings.doc_importing))
                                }
                            }
                            doc.errorMessage != null -> {
                                Text(
                                    text = doc.errorMessage,
                                    color = MaterialTheme.colorScheme.error,
                                )
                            }
                            else -> {
                                Column {
                                    doc.author?.let { author ->
                                        Text(
                                            text = author,
                                            style = MaterialTheme.typography.bodyMedium,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                        Spacer(modifier = Modifier.height(4.dp))
                                    }
                                    doc.subtitle?.let { sub ->
                                        Text(
                                            text = sub,
                                            style = MaterialTheme.typography.labelLarge,
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                    if (doc.kind == DocumentKind.EPUB && !doc.isReflowableEpub) {
                                        Spacer(modifier = Modifier.height(10.dp))
                                        Text(
                                            text = stringResource(MR.strings.doc_comic_epub_notice),
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                                        )
                                    }
                                }
                            }
                        }
                    },
                    confirmButton = {
                        if (doc != null && doc.errorMessage == null && !isImporting) {
                            Column(
                                modifier = Modifier.fillMaxWidth(),
                                verticalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                val canOpenNow = doc.kind == DocumentKind.PDF ||
                                    (doc.kind == DocumentKind.EPUB && doc.isReflowableEpub)
                                if (canOpenNow && uri != null) {
                                    Button(
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            val readerIntent = when (doc.kind) {
                                                DocumentKind.PDF -> ExternalPdfActivity.newIntent(
                                                    this@LocalDocumentActivity,
                                                    uri,
                                                    doc.title,
                                                )
                                                DocumentKind.EPUB -> NovelReaderActivity.newExternalEpubIntent(
                                                    this@LocalDocumentActivity,
                                                    uri,
                                                    doc.title,
                                                )
                                                null -> null
                                            }
                                            readerIntent?.apply {
                                                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                                clipData = android.content.ClipData.newRawUri("", uri)
                                            }?.let { startActivity(it) }
                                            finish()
                                        },
                                    ) {
                                        Text(stringResource(MR.strings.doc_action_read_now))
                                    }
                                }

                                if (uri != null) {
                                    OutlinedButton(
                                        modifier = Modifier.fillMaxWidth(),
                                        onClick = {
                                            isImporting = true
                                            scope.launch {
                                                val res = LocalDocumentImporter.importToLocalLibrary(
                                                    this@LocalDocumentActivity,
                                                    uri,
                                                    doc,
                                                )
                                                isImporting = false
                                                res.onSuccess { mangaId ->
                                                    startActivity(
                                                        Intent(
                                                            this@LocalDocumentActivity,
                                                            MainActivity::class.java,
                                                        ).apply {
                                                            action = Constants.SHORTCUT_MANGA
                                                            putExtra(Constants.MANGA_EXTRA, mangaId)
                                                            addFlags(
                                                                Intent.FLAG_ACTIVITY_CLEAR_TOP or
                                                                    Intent.FLAG_ACTIVITY_NEW_TASK,
                                                            )
                                                        },
                                                    )
                                                    finish()
                                                }.onFailure { err ->
                                                    toast(err.message ?: "Erro ao adicionar à biblioteca")
                                                }
                                            }
                                        },
                                    ) {
                                        Text(stringResource(MR.strings.doc_action_add_library))
                                    }
                                }

                                TextButton(
                                    modifier = Modifier.align(Alignment.End),
                                    onClick = { finish() },
                                ) {
                                    Text(stringResource(MR.strings.action_cancel))
                                }
                            }
                        } else if (!isImporting) {
                            TextButton(onClick = { finish() }) {
                                Text(stringResource(MR.strings.action_cancel))
                            }
                        }
                    },
                )
            }
        }
    }
}
