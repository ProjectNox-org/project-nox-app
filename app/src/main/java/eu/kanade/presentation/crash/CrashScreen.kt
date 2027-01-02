package eu.kanade.presentation.crash

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.BugReport
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.util.CrashLogUtil
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_copy_to_clipboard
import tachiyomi.i18n.app_name
import tachiyomi.i18n.copied_to_clipboard
import tachiyomi.i18n.crash_screen_description
import tachiyomi.i18n.crash_screen_restart_application
import tachiyomi.i18n.crash_screen_title
import tachiyomi.i18n.pref_dump_crash_logs
import tachiyomi.i18n.unknown_error
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.InfoScreen

private val StandaloneDarkColorScheme: ColorScheme = darkColorScheme(
    primary = Color(0xFFB69DF8),
    onPrimary = Color(0xFF230F4F),
    background = Color(0xFF131118),
    onBackground = Color(0xFFE7E0EC),
    surface = Color(0xFF131118),
    onSurface = Color(0xFFE7E0EC),
    surfaceVariant = Color(0xFF241F2D),
    onSurfaceVariant = Color(0xFFCAC4D0),
)

private val StandaloneLightColorScheme: ColorScheme = lightColorScheme(
    primary = Color(0xFF6750A4),
    onPrimary = Color.White,
    background = Color(0xFFFEF7FF),
    onBackground = Color(0xFF1D1B20),
    surface = Color(0xFFFEF7FF),
    onSurface = Color(0xFF1D1B20),
    surfaceVariant = Color(0xFFE7E0EC),
    onSurfaceVariant = Color(0xFF49454F),
)

@Composable
fun CrashScreen(
    exception: Throwable?,
    onRestartClick: () -> Unit,
) {
    val colorScheme = if (isSystemInDarkTheme()) StandaloneDarkColorScheme else StandaloneLightColorScheme
    MaterialTheme(colorScheme = colorScheme) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            CrashScreenContent(
                exception = exception,
                onRestartClick = onRestartClick,
            )
        }
    }
}

@Composable
private fun CrashScreenContent(
    exception: Throwable?,
    onRestartClick: () -> Unit,
) {
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val fallbackUnknownError = stringResource(MR.strings.unknown_error)
    val fullTrace = remember(exception, fallbackUnknownError) {
        exception?.stackTraceToString()?.takeIf { it.isNotBlank() }
            ?: exception?.toString()
            ?: fallbackUnknownError
    }

    InfoScreen(
        icon = Icons.Outlined.BugReport,
        headingText = stringResource(MR.strings.crash_screen_title),
        subtitleText = stringResource(MR.strings.crash_screen_description, stringResource(MR.strings.app_name)),
        acceptText = stringResource(MR.strings.pref_dump_crash_logs),
        onAcceptClick = {
            scope.launch {
                runCatching { CrashLogUtil(context).dumpLogs(exception) }
            }
        },
        rejectText = stringResource(MR.strings.crash_screen_restart_application),
        onRejectClick = onRestartClick,
    ) {
        Column(
            modifier = Modifier
                .padding(vertical = MaterialTheme.padding.small)
                .fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End,
            ) {
                OutlinedButton(
                    onClick = {
                        runCatching {
                            val cm = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
                            cm.setPrimaryClip(ClipData.newPlainText("nox_crash_trace", fullTrace))
                            context.toast(MR.strings.copied_to_clipboard)
                        }
                    },
                ) {
                    androidx.compose.material3.Icon(
                        imageVector = Icons.Outlined.ContentCopy,
                        contentDescription = null,
                        modifier = Modifier.padding(end = 6.dp),
                    )
                    Text(stringResource(MR.strings.action_copy_to_clipboard))
                }
            }
            Box(
                modifier = Modifier
                    .clip(MaterialTheme.shapes.small)
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .horizontalScroll(rememberScrollState()),
            ) {
                SelectionContainer {
                    Text(
                        text = fullTrace,
                        modifier = Modifier.padding(all = MaterialTheme.padding.small),
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall.copy(fontFamily = FontFamily.Monospace),
                    )
                }
            }
        }
    }
}

@PreviewLightDark
@Composable
private fun CrashScreenPreview() {
    CrashScreen(exception = RuntimeException("Dummy")) {}
}
