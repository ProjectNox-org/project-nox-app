package eu.kanade.tachiyomi.ui.translation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.DeleteSweep
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.translation.TranslationHistoryStore
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.pref_clear_history
import tachiyomi.i18n.translation_history_clear_confirm_body
import tachiyomi.i18n.translation_history_clear_confirm_title
import tachiyomi.i18n.translation_history_empty
import tachiyomi.i18n.translation_history_open_work
import tachiyomi.i18n.translation_history_pages_progress
import tachiyomi.i18n.translation_history_remove_entry
import tachiyomi.i18n.translation_history_title
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.text.DateFormat
import java.util.Date

/**
 * Consultable translation history (Issue #111 §22.7).
 * Clearing history NEVER deletes translated chapter files from disk.
 */
object TranslationHistoryScreen : Screen() {

    @Suppress("unused")
    private fun readResolve(): Any = TranslationHistoryScreen

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val context = LocalContext.current
        val store = remember(context) { TranslationHistoryStore.defaultInstance(context) }
        val entries by store.entriesFlow.collectAsState()
        var confirmClear by remember { mutableStateOf(false) }

        LaunchedEffect(Unit) { store.loadAll() }

        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectPrefAsState()
        val isBackgroundActive = backgroundStyle != AppBackgroundStyle.NONE

        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
            NoxAppBackground(
                modifier = Modifier.fillMaxSize(),
                animationsOverride = if (navigator.lastItem != this) false else null,
            ) {
                Scaffold(
                    containerColor = if (isBackgroundActive) Color.Transparent else MaterialTheme.colorScheme.background,
                    topBar = { scrollBehavior ->
                        AppBar(
                            title = stringResource(MR.strings.translation_history_title),
                            navigateUp = navigator::pop,
                            scrollBehavior = scrollBehavior,
                            backgroundColor = if (isBackgroundActive) Color.Transparent else null,
                            actions = {
                                if (entries.isNotEmpty()) {
                                    AppBarActions(
                                        listOf(
                                            AppBar.Action(
                                                title = stringResource(MR.strings.pref_clear_history),
                                                icon = Icons.Outlined.DeleteSweep,
                                                onClick = { confirmClear = true },
                                            ),
                                        ),
                                    )
                                }
                            },
                        )
                    },
                ) { contentPadding ->
            if (entries.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(contentPadding)
                        .padding(32.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(
                        imageVector = Icons.Outlined.History,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(56.dp),
                    )
                    Spacer(Modifier.height(14.dp))
                    Text(
                        text = stringResource(MR.strings.translation_history_empty),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                    )
                }
            } else {
                val df = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT) }
                val layoutDirection = LocalLayoutDirection.current
                LazyColumn(
                    contentPadding = PaddingValues(
                        top = contentPadding.calculateTopPadding() + 8.dp,
                        bottom = contentPadding.calculateBottomPadding() + 24.dp,
                        start = contentPadding.calculateStartPadding(layoutDirection) + 14.dp,
                        end = contentPadding.calculateEndPadding(layoutDirection) + 14.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    items(entries, key = { it.id }) { e ->
                        Surface(
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceContainer,
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Text(e.mangaTitle, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.SemiBold, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(e.chapterName, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
                                    Text(
                                        text = "${e.fromLang} → ${e.toLang} · ${e.result.labelPtBr()} · ${stringResource(MR.strings.translation_history_pages_progress, e.pagesCompleted, e.totalPages)} · ${df.format(Date(e.finishedAtMs))}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    )
                                    if (!e.errorMessage.isNullOrBlank()) {
                                        Text(
                                            text = e.errorMessage,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = MaterialTheme.colorScheme.error,
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                IconButton(onClick = { navigator.push(MangaScreen(e.mangaId)) }) {
                                    Icon(Icons.Outlined.MenuBook, contentDescription = stringResource(MR.strings.translation_history_open_work))
                                }
                                IconButton(onClick = { store.remove(e.id) }) {
                                    Icon(Icons.Outlined.DeleteOutline, contentDescription = stringResource(MR.strings.translation_history_remove_entry))
                                }
                            }
                        }
                    }
                }
            }
        }

        if (confirmClear) {
            AlertDialog(
                onDismissRequest = { confirmClear = false },
                title = { Text(stringResource(MR.strings.translation_history_clear_confirm_title)) },
                text = { Text(stringResource(MR.strings.translation_history_clear_confirm_body)) },
                confirmButton = {
                    TextButton(
                        onClick = { confirmClear = false; store.clearAll() },
                        colors = ButtonDefaults.textButtonColors(contentColor = MaterialTheme.colorScheme.error),
                    ) { Text(stringResource(MR.strings.pref_clear_history)) }
                },
                dismissButton = {
                    TextButton(onClick = { confirmClear = false }) { Text(stringResource(MR.strings.action_cancel)) }
                },
            )
        }
            }
        }
    }
}
