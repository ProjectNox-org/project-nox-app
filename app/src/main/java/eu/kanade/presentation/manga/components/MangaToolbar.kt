package eu.kanade.presentation.manga.components

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudUpload
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.FlipToBack
import androidx.compose.material.icons.outlined.SelectAll
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.surfaceColorAtElevation
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.AppBarActions
import eu.kanade.presentation.components.AppBarTitle
import eu.kanade.presentation.components.DownloadDropdownMenu
import eu.kanade.presentation.manga.DownloadAction
import eu.kanade.presentation.translation.TranslationGlossaryScreen
import eu.kanade.tachiyomi.data.telegram.TelegramCloudManager
import kotlinx.coroutines.launch
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.domain.telegram.TelegramPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_disable_automatic_translation
import tachiyomi.i18n.action_edit_categories
import tachiyomi.i18n.action_edit_info
import tachiyomi.i18n.action_enable_automatic_translation
import tachiyomi.i18n.action_export_epub
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.action_manage_sources
import tachiyomi.i18n.action_migrate
import tachiyomi.i18n.action_notes
import tachiyomi.i18n.action_select_all
import tachiyomi.i18n.action_select_inverse
import tachiyomi.i18n.action_select_translated
import tachiyomi.i18n.action_share
import tachiyomi.i18n.action_translate_downloaded_chapters
import tachiyomi.i18n.action_webview_refresh
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.translation_glossary_title
import tachiyomi.i18n.manga_download
import tachiyomi.i18n.telegram_cloud_checking_toast
import tachiyomi.i18n.telegram_cloud_download_saved
import tachiyomi.i18n.telegram_cloud_no_chapters_found
import tachiyomi.i18n.telegram_cloud_pull_action
import tachiyomi.i18n.telegram_cloud_send_action
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.theme.active
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
fun MangaToolbar(
    title: String,
    hasFilters: Boolean,
    navigateUp: () -> Unit,
    onClickFilter: () -> Unit,
    onClickShare: (() -> Unit)?,
    onClickDownload: ((DownloadAction) -> Unit)?,
    onClickTranslateDownloaded: (() -> Unit)?,
    onClickEditCategory: (() -> Unit)?,
    onClickRefresh: () -> Unit,
    onClickMigrate: (() -> Unit)?,
    onClickManageMergeSources: (() -> Unit)? = null,
    onClickEditNotes: () -> Unit,
    onClickEditInfo: (() -> Unit)? = null,
    automaticTranslationEnabled: Boolean,
    onClickToggleAutomaticTranslation: (() -> Unit)? = null,
    onClickExportEpub: (() -> Unit)? = null,
    isAnime: Boolean = false,
    isLocalSource: Boolean = false,
    onClickUploadToTelegramCloud: (() -> Unit)? = null,
    mangaDescription: String = "",
    mangaGenresText: String = "",

    // For action mode
    actionModeCounter: Int,
    onCancelActionMode: () -> Unit,
    onSelectAll: () -> Unit,
    onInvertSelection: () -> Unit,
    onSelectTranslated: (() -> Unit)? = null,

    titleAlphaProvider: () -> Float,
    backgroundAlphaProvider: () -> Float,
    modifier: Modifier = Modifier,
) {
    val navigator = LocalNavigator.currentOrThrow
    val isActionMode = actionModeCounter > 0
    val scope = rememberCoroutineScope()
    val context = LocalContext.current
    val cloudManager = remember { Injekt.get<TelegramCloudManager>() }
    val telegramPrefs = remember { Injekt.get<TelegramPreferences>() }
    val bgActive = eu.kanade.presentation.theme.background.LocalNoxBackgroundActive.current
    val baseToolbarColor = if (bgActive && !isActionMode) {
        MaterialTheme.colorScheme.background
    } else {
        MaterialTheme.colorScheme.surfaceColorAtElevation(3.dp)
    }
    val resolvedToolbarBg = if (isActionMode) baseToolbarColor else Color.Transparent
    AppBar(
        titleContent = {
            if (isActionMode) {
                AppBarTitle(actionModeCounter.toString())
            } else {
                AppBarTitle(
                    title,
                    modifier = Modifier.graphicsLayer { alpha = titleAlphaProvider() },
                )
            }
        },
        modifier = modifier.drawBehind {
            if (!isActionMode) {
                val a = backgroundAlphaProvider().coerceIn(0f, 1f)
                val targetAlpha = if (bgActive) 0.98f * a else a
                if (targetAlpha > 0f) {
                    drawRect(color = baseToolbarColor.copy(alpha = targetAlpha))
                }
            }
        },
        backgroundColor = resolvedToolbarBg,
        navigateUp = navigateUp,
        actions = {
            var downloadExpanded by remember { mutableStateOf(false) }
            if (onClickDownload != null) {
                val onDismissRequest = { downloadExpanded = false }
                DownloadDropdownMenu(
                    expanded = downloadExpanded,
                    onDismissRequest = onDismissRequest,
                    onDownloadClicked = onClickDownload,
                )
            }

            val filterTint = if (hasFilters) MaterialTheme.colorScheme.active else LocalContentColor.current
            AppBarActions(
                actions = buildList {
                    if (isActionMode) {
                        if (onClickUploadToTelegramCloud != null) {
                            add(
                                AppBar.Action(
                                    title = stringResource(MR.strings.telegram_cloud_send_action),
                                    icon = Icons.Outlined.CloudUpload,
                                    onClick = onClickUploadToTelegramCloud,
                                ),
                            )
                        }
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.action_select_all),
                                icon = Icons.Outlined.SelectAll,
                                onClick = onSelectAll,
                            ),
                        )
                        if (onSelectTranslated != null) {
                            add(
                                AppBar.Action(
                                    title = stringResource(MR.strings.action_select_translated),
                                    icon = Icons.Outlined.Translate,
                                    onClick = onSelectTranslated,
                                ),
                            )
                        }
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.action_select_inverse),
                                icon = Icons.Outlined.FlipToBack,
                                onClick = onInvertSelection,
                            ),
                        )
                        return@buildList
                    }
                    if (onClickDownload != null) {
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.manga_download),
                                icon = Icons.Outlined.Download,
                                onClick = { downloadExpanded = !downloadExpanded },
                            ),
                        )
                    }
                    if (!isAnime && onClickTranslateDownloaded != null) {
                        add(
                            AppBar.Action(
                                title = stringResource(MR.strings.action_translate_downloaded_chapters),
                                icon = Icons.Outlined.Translate,
                                onClick = onClickTranslateDownloaded,
                            ),
                        )
                    }
                    add(
                        AppBar.Action(
                            title = stringResource(MR.strings.action_filter),
                            icon = Icons.Outlined.FilterList,
                            iconTint = filterTint,
                            onClick = onClickFilter,
                        ),
                    )
                    add(
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.action_webview_refresh),
                            onClick = onClickRefresh,
                        ),
                    )
                    if (onClickEditCategory != null) {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_edit_categories),
                                onClick = onClickEditCategory,
                            ),
                        )
                    }
                    if (onClickManageMergeSources != null) {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_manage_sources),
                                onClick = onClickManageMergeSources,
                            ),
                        )
                    }
                    if (onClickMigrate != null) {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_migrate),
                                onClick = onClickMigrate,
                            ),
                        )
                    }
                    if (onClickShare != null) {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_share),
                                onClick = onClickShare,
                            ),
                        )
                    }
                    if (!isAnime && onClickToggleAutomaticTranslation != null) {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(ATMR.strings.translation_glossary_title),
                                onClick = {
                                    navigator.push(
                                        TranslationGlossaryScreen(
                                            mangaTitle = title,
                                            mangaDescription = mangaDescription,
                                            mangaGenresText = mangaGenresText,
                                        ),
                                    )
                                },
                            ),
                        )
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(
                                    if (automaticTranslationEnabled) {
                                        MR.strings.action_disable_automatic_translation
                                    } else {
                                        MR.strings.action_enable_automatic_translation
                                    },
                                ),
                                onClick = onClickToggleAutomaticTranslation,
                            ),
                        )
                    }
                    add(
                        AppBar.OverflowAction(
                            title = stringResource(MR.strings.action_notes),
                            onClick = onClickEditNotes,
                        ),
                    )
                    if (onClickEditInfo != null) {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_edit_info),
                                onClick = onClickEditInfo,
                            ),
                        )
                    }
                    if (onClickExportEpub != null) {
                        add(
                            AppBar.OverflowAction(
                                title = stringResource(MR.strings.action_export_epub),
                                onClick = onClickExportEpub,
                            ),
                        )
                    }
                    if (!isAnime) {
                        if (onClickUploadToTelegramCloud != null) {
                            add(
                                AppBar.OverflowAction(
                                    title = stringResource(MR.strings.telegram_cloud_send_action),
                                    onClick = onClickUploadToTelegramCloud,
                                ),
                            )
                        }
                        if (telegramPrefs.enableTelegramCloud.get() || telegramPrefs.chatId.get().isNotBlank()) {
                            add(
                                AppBar.OverflowAction(
                                    title = stringResource(MR.strings.telegram_cloud_pull_action),
                                    onClick = {
                                        scope.launch {
                                            android.widget.Toast.makeText(
                                                context,
                                                context.stringResource(MR.strings.telegram_cloud_checking_toast, title),
                                                android.widget.Toast.LENGTH_SHORT,
                                            ).show()
                                            val success = cloudManager.downloadMangaToLocalSource(title)
                                            if (success) {
                                                android.widget.Toast.makeText(
                                                    context,
                                                    context.stringResource(MR.strings.telegram_cloud_download_saved, title),
                                                    android.widget.Toast.LENGTH_LONG,
                                                ).show()
                                            } else {
                                                android.widget.Toast.makeText(
                                                    context,
                                                    context.stringResource(
                                                        MR.strings.telegram_cloud_no_chapters_found,
                                                        title,
                                                    ),
                                                    android.widget.Toast.LENGTH_LONG,
                                                ).show()
                                            }
                                        }
                                    },
                                ),
                            )
                        }
                    }
                },
            )
        },
        isActionMode = isActionMode,
        onCancelActionMode = onCancelActionMode,
    )
}
