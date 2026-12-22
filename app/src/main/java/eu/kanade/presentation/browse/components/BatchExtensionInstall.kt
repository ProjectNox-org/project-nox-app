package eu.kanade.presentation.browse.components

import android.app.ActivityManager
import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_ok
import tachiyomi.i18n.ext_install_all_action
import tachiyomi.i18n.ext_install_all_confirm
import tachiyomi.i18n.ext_install_all_count
import tachiyomi.i18n.ext_install_all_done_title
import tachiyomi.i18n.ext_install_all_progress
import tachiyomi.i18n.ext_install_all_summary
import tachiyomi.i18n.ext_install_all_title

private val NoxAccentYellow = Color(0xFFFACC15)

data class BatchInstallProgress(
    val total: Int,
    val completed: Int,
    val failed: Int,
    val currentName: String,
)

data class BatchInstallSummary(
    val installed: Int,
    val failed: Int,
)

fun batchInstallConcurrencyLimit(context: Context): Int {
    val am = context.getSystemService(Context.ACTIVITY_SERVICE) as? ActivityManager
    return if (am?.isLowRamDevice == true) 2 else 3
}

@Composable
fun BatchInstallActionBar(
    availableCount: Int,
    isRunning: Boolean,
    onClickInstallAll: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (availableCount <= 0 || isRunning) return
    Surface(
        onClick = onClickInstallAll,
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
        border = BorderStroke(1.dp, NoxAccentYellow.copy(alpha = 0.55f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.Download,
                contentDescription = null,
                tint = NoxAccentYellow,
                modifier = Modifier.size(20.dp),
            )
            Text(
                text = stringResource(MR.strings.ext_install_all_count, availableCount),
                style = MaterialTheme.typography.labelLarge,
                fontWeight = FontWeight.SemiBold,
                color = MaterialTheme.colorScheme.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
fun BatchInstallProgressBanner(
    progress: BatchInstallProgress,
    onCancel: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val fraction = (progress.completed + progress.failed).toFloat() / progress.total.coerceAtLeast(1)
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, NoxAccentYellow.copy(alpha = 0.55f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = stringResource(
                            MR.strings.ext_install_all_progress,
                            progress.completed + progress.failed,
                            progress.total,
                        ),
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = FontWeight.SemiBold,
                        color = NoxAccentYellow,
                    )
                    if (progress.currentName.isNotBlank()) {
                        Text(
                            text = progress.currentName,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
                TextButton(
                    onClick = onCancel,
                    colors = ButtonDefaults.textButtonColors(contentColor = NoxAccentYellow),
                ) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            }
            LinearProgressIndicator(
                progress = { fraction.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth(),
                color = NoxAccentYellow,
                trackColor = MaterialTheme.colorScheme.primaryContainer,
            )
        }
    }
}

@Composable
fun BatchInstallConfirmDialog(
    count: Int,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MR.strings.ext_install_all_title)) },
        text = { Text(text = stringResource(MR.strings.ext_install_all_confirm, count)) },
        confirmButton = {
            TextButton(
                onClick = {
                    onConfirm()
                    onDismiss()
                },
                colors = ButtonDefaults.textButtonColors(contentColor = NoxAccentYellow),
            ) {
                Text(text = stringResource(MR.strings.ext_install_all_action))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
fun BatchInstallSummaryDialog(
    summary: BatchInstallSummary,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(text = stringResource(MR.strings.ext_install_all_done_title)) },
        text = {
            Text(
                text = stringResource(
                    MR.strings.ext_install_all_summary,
                    summary.installed,
                    summary.failed,
                ),
            )
        },
        confirmButton = {
            TextButton(
                onClick = onDismiss,
                colors = ButtonDefaults.textButtonColors(contentColor = NoxAccentYellow),
            ) {
                Text(text = stringResource(MR.strings.action_ok))
            }
        },
    )
}
