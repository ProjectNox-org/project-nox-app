package eu.kanade.tachiyomi.ui.browse.novel

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GetApp
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.painter.ColorPainter
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import eu.kanade.presentation.browse.components.BaseBrowseItem
import eu.kanade.presentation.browse.components.ExtensionRepoFilterBar
import eu.kanade.presentation.browse.components.formatCompactRepoOriginLabel
import eu.kanade.presentation.browse.components.formatRepoOriginLabel
import eu.kanade.presentation.manga.components.DotSeparatorNoSpaceText
import eu.kanade.presentation.util.rememberResourceBitmapPainter
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.extension.novel.model.NovelExtension
import eu.kanade.tachiyomi.extension.novel.model.NovelPlugin
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_close
import tachiyomi.i18n.action_open_in_web_view
import tachiyomi.i18n.action_settings
import tachiyomi.i18n.empty_screen
import tachiyomi.i18n.ext_badge_local_dev
import tachiyomi.i18n.ext_confirm_remove
import tachiyomi.i18n.ext_info_language
import tachiyomi.i18n.ext_install
import tachiyomi.i18n.ext_installed
import tachiyomi.i18n.ext_novel_empty_filtered
import tachiyomi.i18n.ext_novel_empty_no_repos
import tachiyomi.i18n.ext_novel_empty_repo
import tachiyomi.i18n.ext_novel_empty_search
import tachiyomi.i18n.ext_uninstall
import tachiyomi.i18n.ext_update
import tachiyomi.i18n.ext_update_all_count
import tachiyomi.i18n.ext_updates_pending
import tachiyomi.i18n.label_update_available
import tachiyomi.i18n.no_results_found
import tachiyomi.i18n.version
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.icons.FlagEmoji
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.theme.header
import tachiyomi.presentation.core.util.secondaryItemAlpha

private val novelIconPlaceholderPainter = ColorPainter(Color(0x1F888888))

@Composable
fun NovelsScreen(
    state: NovelsViewModel.State,
    contentPadding: PaddingValues,
    searchQuery: String? = null,
    selectionMode: Boolean = false,
    selectedIds: Set<String> = emptySet(),
    onToggleSelect: (String) -> Unit = {},
    onInstallExtension: (NovelPlugin) -> Unit,
    onUninstallExtension: (String) -> Unit,
    onUpdateExtension: (NovelExtension.Installed) -> Unit,
    onUpdateAll: () -> Unit = {},
    batchInProgress: Boolean = false,
    onOpenWebView: (NovelPlugin) -> Unit,
    onSelectRepo: (String?) -> Unit = {},
    onToggleGroupByRepo: () -> Unit = {},
) {
    var detailsExtension by remember { mutableStateOf<NovelExtension.Installed?>(null) }
    var uninstallConfirmPlugin by remember { mutableStateOf<NovelPlugin?>(null) }
    val listState = rememberLazyListState()
    var lastScrollTrigger by remember { mutableStateOf(Triple(searchQuery, state.selectedRepoUrl, state.groupByRepo)) }
    LaunchedEffect(
        state.isEmpty,
        state.availableSections,
        state.installed,
        state.updates,
        searchQuery,
        state.selectedRepoUrl,
        state.groupByRepo,
    ) {
        val currentTrigger = Triple(searchQuery, state.selectedRepoUrl, state.groupByRepo)
        if (lastScrollTrigger != currentTrigger) {
            lastScrollTrigger = currentTrigger
            listState.scrollToItem(0)
        }
    }

    FastScrollLazyColumn(
        state = listState,
        contentPadding = contentPadding,
    ) {
        if (state.availableRepos.isNotEmpty()) {
            item(key = "novel-repo-filter-bar", contentType = "repoFilterBar") {
                ExtensionRepoFilterBar(
                    repos = state.availableRepos,
                    selectedRepoUrl = state.selectedRepoUrl,
                    groupByRepo = state.groupByRepo,
                    onSelectRepo = onSelectRepo,
                    onToggleGroupByRepo = onToggleGroupByRepo,
                )
            }
        }

        if (state.isEmpty) {
            item(key = "novel-empty-state", contentType = "emptyState") {
                val msg = when {
                    !searchQuery.isNullOrBlank() -> stringResource(MR.strings.ext_novel_empty_search, searchQuery)
                    state.selectedRepoUrl != null -> stringResource(MR.strings.ext_novel_empty_repo)
                    state.availableRepos.isEmpty() -> stringResource(MR.strings.ext_novel_empty_no_repos)
                    else -> stringResource(MR.strings.ext_novel_empty_filtered)
                }
                EmptyScreen(
                    message = msg,
                    modifier = Modifier.fillParentMaxHeight(0.65f),
                )
            }
        }

        if (state.updates.isNotEmpty()) {
            item(key = "novel-header-updates", contentType = "novelHeader") {
                Row(
                    modifier = Modifier
                        .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                ) {
                    Text(
                        text = stringResource(MR.strings.ext_updates_pending),
                        style = MaterialTheme.typography.header,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = onUpdateAll, enabled = !batchInProgress) {
                        Text(text = stringResource(MR.strings.ext_update_all_count, state.updates.size))
                    }
                }
            }
            items(
                items = state.updates,
                key = { "update_${it.plugin.id}_${it.plugin.repoUrl.orEmpty()}" },
                contentType = { "novelExtension" },
            ) { extension ->
                val isSel = extension.plugin.id in selectedIds
                NovelExtensionItem(
                    extension = extension,
                    selectionMode = selectionMode,
                    selected = isSel,
                    onOpenDetails = {
                        if (selectionMode) onToggleSelect(extension.plugin.id) else detailsExtension = extension
                    },
                    onAction = {
                        if (selectionMode) onToggleSelect(extension.plugin.id) else onUpdateExtension(extension)
                    },
                    onOpenWebView = { onOpenWebView(extension.plugin) },
                    isUpdate = true,
                )
            }
        }

        if (state.installed.isNotEmpty()) {
            item(key = "novel-header-installed", contentType = "novelHeader") {
                Text(
                    text = stringResource(MR.strings.ext_installed),
                    modifier = Modifier
                        .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
                    style = MaterialTheme.typography.header,
                )
            }
            items(
                items = state.installed,
                key = { "installed_${it.plugin.id}_${it.plugin.repoUrl.orEmpty()}" },
                contentType = { "novelExtension" },
            ) { extension ->
                NovelExtensionItem(
                    extension = extension,
                    selectionMode = selectionMode,
                    selected = extension.plugin.id in selectedIds,
                    onOpenDetails = {
                        if (selectionMode) onToggleSelect(extension.plugin.id) else detailsExtension = extension
                    },
                    onAction = {
                        if (selectionMode) onToggleSelect(extension.plugin.id) else detailsExtension = extension
                    },
                    onOpenWebView = { onOpenWebView(extension.plugin) },
                    isUpdate = false,
                )
            }
        }

        state.availableSections.forEachIndexed { sectionIndex, (sectionHeader, sectionItems) ->
            item(key = "novel-header-available-$sectionIndex-$sectionHeader", contentType = "novelHeader") {
                Text(
                    text = sectionHeader,
                    modifier = Modifier
                        .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
                    style = MaterialTheme.typography.header,
                )
            }
            items(
                items = sectionItems,
                key = { "available_${sectionIndex}_${it.plugin.id}_${it.plugin.lang}_${it.plugin.repoUrl.orEmpty()}" },
                contentType = { "novelExtension" },
            ) { extension ->
                val isSel = extension.plugin.id in selectedIds
                NovelExtensionItem(
                    extension = extension,
                    selectionMode = selectionMode,
                    selected = isSel,
                    onOpenDetails = {
                        if (selectionMode) onToggleSelect(extension.plugin.id) else onInstallExtension(extension.plugin)
                    },
                    onAction = {
                        if (selectionMode) onToggleSelect(extension.plugin.id) else onInstallExtension(extension.plugin)
                    },
                    onOpenWebView = { onOpenWebView(extension.plugin) },
                    isUpdate = false,
                )
            }
        }
    }

    detailsExtension?.let { installed ->
        NovelExtensionDetailsDialog(
            extension = installed,
            onDismissRequest = { detailsExtension = null },
            onUpdate = {
                detailsExtension = null
                onUpdateExtension(installed)
            },
            onUninstall = {
                detailsExtension = null
                uninstallConfirmPlugin = installed.plugin
            },
            onOpenWebView = {
                detailsExtension = null
                onOpenWebView(installed.plugin)
            },
        )
    }

    uninstallConfirmPlugin?.let { plugin ->
        AlertDialog(
            onDismissRequest = { uninstallConfirmPlugin = null },
            title = { Text(text = stringResource(MR.strings.ext_confirm_remove)) },
            text = { Text(text = plugin.name) },
            confirmButton = {
                TextButton(
                    onClick = {
                        val id = plugin.id
                        uninstallConfirmPlugin = null
                        onUninstallExtension(id)
                    },
                ) {
                    Text(text = stringResource(MR.strings.ext_uninstall), color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = { uninstallConfirmPlugin = null }) {
                    Text(text = stringResource(MR.strings.action_cancel))
                }
            },
        )
    }
}

@Composable
private fun NovelExtensionItem(
    extension: NovelExtension,
    onOpenDetails: () -> Unit,
    onAction: () -> Unit,
    onOpenWebView: () -> Unit,
    isUpdate: Boolean,
    modifier: Modifier = Modifier,
    selectionMode: Boolean = false,
    selected: Boolean = false,
) {
    BaseBrowseItem(
        modifier = modifier,
        onClickItem = onOpenDetails,
        icon = {
            if (selectionMode) {
                androidx.compose.material3.Checkbox(
                    checked = selected,
                    onCheckedChange = { onOpenDetails() },
                )
            } else if (!extension.plugin.iconUrl.isNullOrEmpty()) {
                val context = LocalContext.current
                val iconRequest = remember(context, extension.plugin.iconUrl) {
                    ImageRequest.Builder(context)
                        .data(extension.plugin.iconUrl)
                        .size(128)
                        .build()
                }
                AsyncImage(
                    model = iconRequest,
                    contentDescription = null,
                    placeholder = novelIconPlaceholderPainter,
                    error = rememberResourceBitmapPainter(id = R.mipmap.ic_default_source),
                    modifier = Modifier
                        .size(40.dp)
                        .clip(MaterialTheme.shapes.extraSmall),
                )
            } else {
                Icon(
                    imageVector = Icons.Outlined.Settings,
                    contentDescription = null,
                    modifier = Modifier
                        .size(40.dp)
                        .clip(MaterialTheme.shapes.extraSmall),
                    tint = MaterialTheme.colorScheme.primary,
                )
            }
        },
        action = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (extension.plugin.site.isNotBlank()) {
                    IconButton(onClick = onOpenWebView) {
                        Icon(
                            imageVector = Icons.Outlined.Public,
                            contentDescription = stringResource(MR.strings.action_open_in_web_view),
                        )
                    }
                }
                when {
                    isUpdate -> {
                        IconButton(onClick = onAction) {
                            Icon(
                                imageVector = Icons.Outlined.GetApp,
                                contentDescription = stringResource(MR.strings.ext_update),
                                tint = MaterialTheme.colorScheme.primary,
                            )
                        }
                    }
                    extension is NovelExtension.Installed -> {
                        IconButton(onClick = onAction) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = stringResource(MR.strings.action_settings),
                            )
                        }
                    }
                    extension is NovelExtension.Available -> {
                        IconButton(onClick = onAction) {
                            Icon(
                                imageVector = Icons.Outlined.GetApp,
                                contentDescription = stringResource(MR.strings.ext_install),
                            )
                        }
                    }
                }
            }
        },
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = MaterialTheme.padding.medium),
        ) {
            Text(
                text = extension.plugin.name,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyMedium,
            )
            val repoOriginLabel = formatCompactRepoOriginLabel(
                originRepoName = extension.plugin.resolvedRepoName,
                updateRepoName = (extension as? NovelExtension.Installed)?.updateRepoName,
            )
            FlowRow(
                modifier = Modifier.secondaryItemAlpha(),
                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
            ) {
                ProvideTextStyle(value = MaterialTheme.typography.bodySmall) {
                    var hasAlreadyShownAnElement = false
                    if (extension.plugin.lang.isNotEmpty()) {
                        hasAlreadyShownAnElement = true
                        Text(
                            text = FlagEmoji.getEmojiLangFlag(extension.plugin.lang) + " " +
                                LocaleHelper.getSourceDisplayName(extension.plugin.lang, LocalContext.current),
                        )
                    }
                    if (extension.plugin.version.isNotEmpty()) {
                        if (hasAlreadyShownAnElement) DotSeparatorNoSpaceText()
                        hasAlreadyShownAnElement = true
                        Text(text = extension.plugin.version)
                    }
                    if (repoOriginLabel != null) {
                        if (hasAlreadyShownAnElement) DotSeparatorNoSpaceText()
                        hasAlreadyShownAnElement = true
                        Text(
                            text = repoOriginLabel,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    if (isUpdate) {
                        if (hasAlreadyShownAnElement) DotSeparatorNoSpaceText()
                        hasAlreadyShownAnElement = true
                        Text(
                            text = stringResource(MR.strings.ext_update),
                            color = MaterialTheme.colorScheme.primary,
                            fontWeight = FontWeight.Bold,
                        )
                    }
                    if (extension is NovelExtension.Installed && extension.plugin.isLocalDev) {
                        if (hasAlreadyShownAnElement) DotSeparatorNoSpaceText()
                        Text(
                            text = stringResource(MR.strings.ext_badge_local_dev),
                            color = MaterialTheme.colorScheme.tertiary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NovelExtensionDetailsDialog(
    extension: NovelExtension.Installed,
    onDismissRequest: () -> Unit,
    onUpdate: () -> Unit,
    onUninstall: () -> Unit,
    onOpenWebView: () -> Unit,
) {
    val plugin = extension.plugin
    AlertDialog(
        onDismissRequest = onDismissRequest,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (!plugin.iconUrl.isNullOrEmpty()) {
                    AsyncImage(
                        model = plugin.iconUrl,
                        contentDescription = null,
                        modifier = Modifier
                            .size(36.dp)
                            .clip(MaterialTheme.shapes.extraSmall),
                    )
                }
                Text(text = plugin.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (plugin.lang.isNotBlank()) {
                    Text(
                        text = "${stringResource(
                            MR.strings.ext_info_language,
                        )}: ${LocaleHelper.getSourceDisplayName(plugin.lang, LocalContext.current)}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                if (plugin.version.isNotBlank()) {
                    Text(
                        text = "${stringResource(MR.strings.version)}: ${plugin.version}",
                        style = MaterialTheme.typography.bodyMedium,
                    )
                }
                val detailRepoLabel = formatRepoOriginLabel(
                    originRepoName = plugin.resolvedRepoName,
                    updateRepoName = extension.updateRepoName,
                )
                if (detailRepoLabel != null) {
                    Text(
                        text = detailRepoLabel,
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                if (extension.hasUpdate) {
                    Text(
                        text = stringResource(MR.strings.label_update_available),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.Bold,
                    )
                }
                if (plugin.site.isNotBlank()) {
                    OutlinedButton(
                        onClick = onOpenWebView,
                        modifier = Modifier.padding(top = 4.dp),
                    ) {
                        Icon(
                            imageVector = Icons.Outlined.Public,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                        )
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(text = stringResource(MR.strings.action_open_in_web_view))
                    }
                }
            }
        },
        confirmButton = {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                if (extension.hasUpdate) {
                    Button(onClick = onUpdate) {
                        Text(text = stringResource(MR.strings.ext_update))
                    }
                }
                Button(
                    onClick = onUninstall,
                    colors = ButtonDefaults.buttonColors(
                        containerColor = MaterialTheme.colorScheme.error,
                        contentColor = MaterialTheme.colorScheme.onError,
                    ),
                ) {
                    Text(text = stringResource(MR.strings.ext_uninstall))
                }
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_close))
            }
        },
    )
}
