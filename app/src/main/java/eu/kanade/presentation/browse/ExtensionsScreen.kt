package eu.kanade.presentation.browse

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.GetApp
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.VerifiedUser
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.browse.components.BaseBrowseItem
import eu.kanade.presentation.browse.components.ExtensionIcon
import eu.kanade.presentation.browse.components.ExtensionRepoFilterBar
import eu.kanade.presentation.browse.components.formatCompactRepoOriginLabel
import eu.kanade.presentation.components.SourcesSearchBox
import eu.kanade.presentation.components.WarningBanner
import eu.kanade.presentation.manga.components.DotSeparatorNoSpaceText
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.presentation.util.rememberRequestPackageInstallsPermissionState
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionUiModel
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsViewModel
import eu.kanade.tachiyomi.util.system.LocaleHelper
import eu.kanade.tachiyomi.util.system.launchRequestPackageInstallsPermission
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_open_in_web_view
import tachiyomi.i18n.action_retry
import tachiyomi.i18n.action_settings
import tachiyomi.i18n.empty_screen
import tachiyomi.i18n.ext_badge_manual
import tachiyomi.i18n.extensionStoresScreen_emptyLabel
import tachiyomi.i18n.ext_badge_sig_mismatch
import tachiyomi.i18n.ext_downloading
import tachiyomi.i18n.ext_install
import tachiyomi.i18n.ext_installer_private
import tachiyomi.i18n.ext_installing
import tachiyomi.i18n.ext_nsfw_short
import tachiyomi.i18n.ext_obsolete
import tachiyomi.i18n.ext_pending
import tachiyomi.i18n.ext_permission_install_apps_warning
import tachiyomi.i18n.ext_trust
import tachiyomi.i18n.ext_uninstall
import tachiyomi.i18n.ext_untrusted
import tachiyomi.i18n.ext_update
import tachiyomi.i18n.ext_update_all
import tachiyomi.i18n.ext_updates_pending
import tachiyomi.i18n.extensionStores
import tachiyomi.i18n.no_results_found
import tachiyomi.i18n.untrusted_extension
import tachiyomi.i18n.untrusted_extension_message
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.material.PullRefresh
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.icons.FlagEmoji
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.EmptyScreenAction
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.theme.header
import tachiyomi.presentation.core.util.plus
import tachiyomi.presentation.core.util.secondaryItemAlpha
import tachiyomi.i18n.action_search_for_extension

private val EXTENSION_SUFFIX_REGEX = Regex(
    " \\((Anikku|Aniyomi|Anime|Novel)\\)$",
    RegexOption.IGNORE_CASE,
)

@Composable
fun ExtensionScreen(
    state: ExtensionsViewModel.State,
    contentPadding: PaddingValues,
    searchQuery: String?,
    onLongClickItem: (Extension) -> Unit,
    onClickItemCancel: (Extension) -> Unit,
    onOpenWebView: (Extension.Available) -> Unit,
    onInstallExtension: (Extension.Available) -> Unit,
    onUninstallExtension: (Extension) -> Unit,
    onUpdateExtension: (Extension.Installed) -> Unit,
    onTrustExtension: (Extension.Untrusted) -> Unit,
    onOpenExtension: (Extension.Installed) -> Unit,
    onClickUpdateAll: () -> Unit,
    onRefresh: () -> Unit,
    onSelectRepo: (String?) -> Unit = {},
    onToggleGroupByRepo: () -> Unit = {},
    onChangeSearchQuery: ((String?) -> Unit)? = null,
    selectionMode: Boolean = false,
    selectedPkgs: Set<String> = emptySet(),
    onToggleSelect: (Extension) -> Unit = {},
) {
    val navigator = LocalNavigator.currentOrThrow
    val layoutDirection = LocalLayoutDirection.current

    PullRefresh(
        refreshing = state.isRefreshing,
        onRefresh = onRefresh,
        enabled = !state.isLoading,
    ) {
        when {
            state.isLoading -> LoadingScreen(Modifier.padding(contentPadding))
            state.isEmpty && state.availableRepos.isEmpty() && searchQuery.isNullOrBlank() -> {
                EmptyScreen(
                    stringRes = MR.strings.extensionStoresScreen_emptyLabel,
                    modifier = Modifier.padding(contentPadding),
                    actions = listOf(
                        EmptyScreenAction(
                            stringRes = MR.strings.extensionStores,
                            icon = Icons.Outlined.Settings,
                            onClick = { navigator.push(ExtensionStoresScreen()) },
                        ),
                    ),
                )
            }
            else -> {
                Column(
                    modifier = Modifier
                        .fillMaxSize()
                        .padding(
                            start = contentPadding.calculateStartPadding(layoutDirection),
                            top = contentPadding.calculateTopPadding(),
                            end = contentPadding.calculateEndPadding(layoutDirection),
                        ),
                ) {
                    if (onChangeSearchQuery != null) {
                        SourcesSearchBox(
                            searchQuery = searchQuery,
                            onChangeSearchQuery = onChangeSearchQuery,
                            placeholderText = stringResource(MR.strings.action_search_for_extension),
                            modifier = Modifier.padding(
                                horizontal = MaterialTheme.padding.medium,
                                vertical = MaterialTheme.padding.small,
                            ),
                        )
                    }
                    val listContentPadding = PaddingValues(
                        bottom = contentPadding.calculateBottomPadding(),
                    )
                    if (state.isEmpty && state.availableRepos.isEmpty()) {
                        EmptyScreen(
                            stringRes = MR.strings.no_results_found,
                            modifier = Modifier
                                .weight(1f)
                                .padding(listContentPadding),
                        )
                    } else {
                        Box(modifier = Modifier.weight(1f)) {
                            ExtensionContent(
                                state = state,
                                contentPadding = listContentPadding,
                                searchQuery = searchQuery,
                                onLongClickItem = onLongClickItem,
                                onClickItemCancel = onClickItemCancel,
                                onOpenWebView = onOpenWebView,
                                onInstallExtension = onInstallExtension,
                                onUninstallExtension = onUninstallExtension,
                                onUpdateExtension = onUpdateExtension,
                                onTrustExtension = onTrustExtension,
                                onOpenExtension = onOpenExtension,
                                onClickUpdateAll = onClickUpdateAll,
                                onSelectRepo = onSelectRepo,
                                onToggleGroupByRepo = onToggleGroupByRepo,
                                selectionMode = selectionMode,
                                selectedPkgs = selectedPkgs,
                                onToggleSelect = onToggleSelect,
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtensionContent(
    state: ExtensionsViewModel.State,
    contentPadding: PaddingValues,
    searchQuery: String?,
    onLongClickItem: (Extension) -> Unit,
    onClickItemCancel: (Extension) -> Unit,
    onOpenWebView: (Extension.Available) -> Unit,
    onInstallExtension: (Extension.Available) -> Unit,
    onUninstallExtension: (Extension) -> Unit,
    onUpdateExtension: (Extension.Installed) -> Unit,
    onTrustExtension: (Extension.Untrusted) -> Unit,
    onOpenExtension: (Extension.Installed) -> Unit,
    onClickUpdateAll: () -> Unit,
    onSelectRepo: (String?) -> Unit,
    onToggleGroupByRepo: () -> Unit,
    selectionMode: Boolean = false,
    selectedPkgs: Set<String> = emptySet(),
    onToggleSelect: (Extension) -> Unit = {},
) {
    val context = LocalContext.current
    var trustState by remember { mutableStateOf<Extension.Untrusted?>(null) }
    val installGranted = rememberRequestPackageInstallsPermissionState(initialValue = true)
    val listState = rememberLazyListState()
    var lastScrollTrigger by remember { mutableStateOf(Triple(searchQuery, state.selectedRepoUrl, state.groupByRepo)) }
    LaunchedEffect(state.items, searchQuery, state.selectedRepoUrl, state.groupByRepo) {
        val currentTrigger = Triple(searchQuery, state.selectedRepoUrl, state.groupByRepo)
        if (lastScrollTrigger != currentTrigger) {
            lastScrollTrigger = currentTrigger
            listState.scrollToItem(0)
        }
    }
    val useAnimations = remember(state.items, searchQuery) {
        if (!searchQuery.isNullOrBlank()) {
            false
        } else {
            var total = 0
            for (list in state.items.values) {
                total += list.size
                if (total > 80) break
            }
            total <= 80
        }
    }
    val keyedSections = remember(state.items) {
        state.items.entries.mapIndexed { sectionIndex, (header, items) ->
            val headerKey = when (header) {
                is ExtensionUiModel.Header.Resource -> "res-${header.textRes}"
                is ExtensionUiModel.Header.Text -> "txt-${header.text}-$sectionIndex"
            }
            val seenCounts = HashMap<String, Int>(items.size)
            val keyedItems = items.map { item ->
                val prefix = when (item.extension) {
                    is Extension.Untrusted -> "untrusted"
                    is Extension.Installed -> "installed"
                    is Extension.Available -> "available"
                }
                val repoPart = when (val ext = item.extension) {
                    is Extension.Available -> ext.store.indexUrl
                    is Extension.Installed -> ext.resolvedStoreIndexUrl.orEmpty()
                    is Extension.Untrusted -> ext.storeIndexUrl.orEmpty()
                }
                val base = "ext-$headerKey-$prefix-${item.extension.pkgName}-${item.extension.versionCode}-$repoPart"
                val count = (seenCounts[base] ?: 0) + 1
                seenCounts[base] = count
                val uniqueKey = if (count == 1) base else "$base#$count"
                uniqueKey to item
            }
            Triple(header, headerKey, keyedItems)
        }
    }

    FastScrollLazyColumn(
        state = listState,
        contentPadding = contentPadding + topSmallPaddingValues,
    ) {
        if (!installGranted && state.installer?.requiresSystemPermission == true) {
            item(key = "extension-permissions-warning") {
                WarningBanner(
                    textRes = MR.strings.ext_permission_install_apps_warning,
                    modifier = Modifier.clickable {
                        context.launchRequestPackageInstallsPermission()
                    },
                )
            }
        }

        if (state.availableRepos.isNotEmpty()) {
            item(key = "extension-repo-filter-bar", contentType = "repoFilterBar") {
                ExtensionRepoFilterBar(
                    repos = state.availableRepos,
                    selectedRepoUrl = state.selectedRepoUrl,
                    groupByRepo = state.groupByRepo,
                    onSelectRepo = onSelectRepo,
                    onToggleGroupByRepo = onToggleGroupByRepo,
                )
            }
        }

        if (keyedSections.isEmpty()) {
            item(key = "extensions-empty-state", contentType = "emptyState") {
                EmptyScreen(
                    stringRes = if (!searchQuery.isNullOrBlank()) {
                        MR.strings.no_results_found
                    } else {
                        MR.strings.empty_screen
                    },
                    modifier = Modifier.fillParentMaxHeight(0.65f),
                )
            }
        }

        keyedSections.forEach { (header, headerKey, keyedItems) ->
            item(
                contentType = "header",
                key = "extensionHeader-$headerKey",
            ) {
                when (header) {
                    is ExtensionUiModel.Header.Resource -> {
                        val action: @Composable RowScope.() -> Unit =
                            if (header.textRes == MR.strings.ext_updates_pending) {
                                {
                                    Button(onClick = { onClickUpdateAll() }) {
                                        Text(
                                            text = stringResource(MR.strings.ext_update_all),
                                            style = LocalTextStyle.current.copy(
                                                color = MaterialTheme.colorScheme.onPrimary,
                                            ),
                                        )
                                    }
                                }
                            } else {
                                {}
                            }
                        ExtensionHeader(
                            textRes = header.textRes,
                            modifier = if (useAnimations) Modifier.animateItem() else Modifier,
                            action = action,
                        )
                    }
                    is ExtensionUiModel.Header.Text -> {
                        ExtensionHeader(
                            text = header.text,
                            modifier = if (useAnimations) Modifier.animateItem() else Modifier,
                        )
                    }
                }
            }

            items(
                items = keyedItems,
                contentType = { "item" },
                key = { (uniqueKey, _) -> uniqueKey },
            ) { (_, item) ->
                ExtensionItem(
                    modifier = if (useAnimations) Modifier.animateItem() else Modifier,
                    item = item,
                    selectionMode = selectionMode,
                    isSelected = item.extension.pkgName in selectedPkgs,
                    onToggleSelect = onToggleSelect,
                    onClickItem = {
                        if (selectionMode) {
                            onToggleSelect(it)
                        } else {
                            when (it) {
                                is Extension.Available -> onInstallExtension(it)
                                is Extension.Installed -> onOpenExtension(it)
                                is Extension.Untrusted -> {
                                    trustState = it
                                }
                            }
                        }
                    },
                    onLongClickItem = onLongClickItem,
                    onClickItemSecondaryAction = {
                        when (it) {
                            is Extension.Available -> onOpenWebView(it)
                            is Extension.Installed -> onOpenExtension(it)
                            else -> {}
                        }
                    },
                    onClickItemCancel = onClickItemCancel,
                    onClickItemAction = {
                        when (it) {
                            is Extension.Available -> onInstallExtension(it)
                            is Extension.Installed -> {
                                if (it.hasUpdate) {
                                    onUpdateExtension(it)
                                } else {
                                    onOpenExtension(it)
                                }
                            }
                            is Extension.Untrusted -> {
                                trustState = it
                            }
                        }
                    },
                )
            }
        }
    }
    if (trustState != null) {
        ExtensionTrustDialog(
            onClickConfirm = {
                onTrustExtension(trustState!!)
                trustState = null
            },
            onClickDismiss = {
                onUninstallExtension(trustState!!)
                trustState = null
            },
            onDismissRequest = {
                trustState = null
            },
        )
    }
}

@Composable
private fun ExtensionItem(
    item: ExtensionUiModel.Item,
    onClickItem: (Extension) -> Unit,
    onLongClickItem: (Extension) -> Unit,
    onClickItemCancel: (Extension) -> Unit,
    onClickItemAction: (Extension) -> Unit,
    onClickItemSecondaryAction: (Extension) -> Unit,
    modifier: Modifier = Modifier,
    selectionMode: Boolean = false,
    isSelected: Boolean = false,
    onToggleSelect: (Extension) -> Unit = {},
) {
    val (extension, installStep) = item
    BaseBrowseItem(
        modifier = modifier,
        onClickItem = { onClickItem(extension) },
        onLongClickItem = { onLongClickItem(extension) },
        icon = {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (selectionMode) {
                    androidx.compose.material3.Checkbox(
                        checked = isSelected,
                        onCheckedChange = { onToggleSelect(extension) },
                    )
                }
                Box(
                    modifier = Modifier
                        .size(40.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    val idle = installStep.isCompleted()
                    if (!idle) {
                        CircularProgressIndicator(
                            modifier = Modifier.size(40.dp),
                            strokeWidth = 2.dp,
                        )
                    }

                    val padding by animateDpAsState(
                        targetValue = if (idle) 0.dp else 8.dp,
                        label = "iconPadding",
                    )
                    ExtensionIcon(
                        extension = extension,
                        modifier = Modifier
                            .matchParentSize()
                            .padding(padding),
                    )
                }
            }
        },
        action = {
            ExtensionItemActions(
                extension = extension,
                installStep = installStep,
                onClickItemCancel = onClickItemCancel,
                onClickItemAction = onClickItemAction,
                onClickItemSecondaryAction = onClickItemSecondaryAction,
            )
        },
    ) {
        ExtensionItemContent(
            extension = extension,
            installStep = installStep,
            modifier = Modifier.weight(1f),
        )
    }
}

@Composable
private fun ExtensionItemContent(
    extension: Extension,
    installStep: InstallStep,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier.padding(start = MaterialTheme.padding.medium),
    ) {
        val displayName = remember(extension.name) {
            extension.name.replace(EXTENSION_SUFFIX_REGEX, "").trim()
        }

        Text(
            text = displayName,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyMedium,
        )
        val repoOriginLabel = when (extension) {
            is Extension.Available -> formatCompactRepoOriginLabel(extension.resolvedStoreName)
            is Extension.Installed -> formatCompactRepoOriginLabel(
                originRepoName = extension.resolvedStoreName,
                updateRepoName = extension.updateStoreName,
            )
            is Extension.Untrusted -> formatCompactRepoOriginLabel(extension.storeName)
        }
        // Won't look good but it's not like we can ellipsize overflowing content
        FlowRow(
            modifier = Modifier.secondaryItemAlpha(),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        ) {
            ProvideTextStyle(value = MaterialTheme.typography.bodySmall) {
                var hasAlreadyShownAnElement = false
                val lang = extension.lang
                if (!lang.isNullOrEmpty()) {
                    hasAlreadyShownAnElement = true
                    Text(
                        text = FlagEmoji.getEmojiLangFlag(lang) + " " +
                            LocaleHelper.getSourceDisplayName(lang, LocalContext.current),
                    )
                }

                if (extension.versionName.isNotEmpty()) {
                    if (hasAlreadyShownAnElement) DotSeparatorNoSpaceText()
                    hasAlreadyShownAnElement = true
                    Text(
                        text = extension.versionName,
                    )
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

                val warning = when {
                    extension is Extension.Untrusted -> MR.strings.ext_untrusted
                    extension is Extension.Installed && extension.isObsolete -> MR.strings.ext_obsolete
                    extension.isNsfw -> MR.strings.ext_nsfw_short
                    else -> null
                }
                if (warning != null) {
                    if (hasAlreadyShownAnElement) DotSeparatorNoSpaceText()
                    hasAlreadyShownAnElement = true
                    Text(
                        text = stringResource(warning).uppercase(),
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                val originBadgeText = when {
                    extension is Extension.Installed && extension.isDebuggable -> "DEV"
                    extension is Extension.Untrusted && extension.isDebuggable -> "DEV"
                    extension is Extension.Installed && extension.hasSignatureMismatch -> stringResource(MR.strings.ext_badge_sig_mismatch)
                    extension is Extension.Installed && extension.isShared && extension.resolvedStoreIndexUrl == null -> stringResource(MR.strings.ext_badge_manual)
                    else -> null
                }
                if (originBadgeText != null) {
                    if (hasAlreadyShownAnElement) DotSeparatorNoSpaceText()
                    hasAlreadyShownAnElement = true
                    Text(
                        text = originBadgeText,
                        color = MaterialTheme.colorScheme.tertiary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }

                if (extension is Extension.Installed && !extension.isShared) {
                    if (hasAlreadyShownAnElement) DotSeparatorNoSpaceText()
                    hasAlreadyShownAnElement = true
                    Text(
                        text = stringResource(MR.strings.ext_installer_private),
                    )
                }

                if (!installStep.isCompleted()) {
                    if (hasAlreadyShownAnElement) DotSeparatorNoSpaceText()
                    Text(
                        text = when (installStep) {
                            InstallStep.Pending -> stringResource(MR.strings.ext_pending)
                            InstallStep.Downloading -> stringResource(MR.strings.ext_downloading)
                            InstallStep.Installing -> stringResource(MR.strings.ext_installing)
                            else -> error("Must not show non-install process text")
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtensionItemActions(
    extension: Extension,
    installStep: InstallStep,
    modifier: Modifier = Modifier,
    onClickItemCancel: (Extension) -> Unit = {},
    onClickItemAction: (Extension) -> Unit = {},
    onClickItemSecondaryAction: (Extension) -> Unit = {},
) {
    val isIdle = installStep.isCompleted()

    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
    ) {
        when {
            !isIdle -> {
                IconButton(onClick = { onClickItemCancel(extension) }) {
                    Icon(
                        imageVector = Icons.Outlined.Close,
                        contentDescription = stringResource(MR.strings.action_cancel),
                    )
                }
            }
            installStep == InstallStep.Error -> {
                IconButton(onClick = { onClickItemAction(extension) }) {
                    Icon(
                        imageVector = Icons.Outlined.Refresh,
                        contentDescription = stringResource(MR.strings.action_retry),
                    )
                }
            }
            installStep == InstallStep.Idle -> {
                when (extension) {
                    is Extension.Installed -> {
                        IconButton(onClick = { onClickItemSecondaryAction(extension) }) {
                            Icon(
                                imageVector = Icons.Outlined.Settings,
                                contentDescription = stringResource(MR.strings.action_settings),
                            )
                        }

                        if (extension.hasUpdate) {
                            IconButton(onClick = { onClickItemAction(extension) }) {
                                Icon(
                                    imageVector = Icons.Outlined.GetApp,
                                    contentDescription = stringResource(MR.strings.ext_update),
                                )
                            }
                        }
                    }
                    is Extension.Untrusted -> {
                        IconButton(onClick = { onClickItemAction(extension) }) {
                            Icon(
                                imageVector = Icons.Outlined.VerifiedUser,
                                contentDescription = stringResource(MR.strings.ext_trust),
                            )
                        }
                    }
                    is Extension.Available -> {
                        if (extension.sources.isNotEmpty()) {
                            IconButton(
                                onClick = { onClickItemSecondaryAction(extension) },
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Public,
                                    contentDescription = stringResource(MR.strings.action_open_in_web_view),
                                )
                            }
                        }

                        IconButton(onClick = { onClickItemAction(extension) }) {
                            Icon(
                                imageVector = Icons.Outlined.GetApp,
                                contentDescription = stringResource(MR.strings.ext_install),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ExtensionHeader(
    textRes: StringResource,
    modifier: Modifier = Modifier,
    action: @Composable RowScope.() -> Unit = {},
) {
    ExtensionHeader(
        text = stringResource(textRes),
        modifier = modifier,
        action = action,
    )
}

@Composable
private fun ExtensionHeader(
    text: String,
    modifier: Modifier = Modifier,
    action: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = modifier.padding(horizontal = MaterialTheme.padding.medium),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = text,
            modifier = Modifier
                .padding(vertical = 8.dp)
                .weight(1f),
            style = MaterialTheme.typography.header,
        )
        action()
    }
}

@Composable
private fun ExtensionTrustDialog(
    onClickConfirm: () -> Unit,
    onClickDismiss: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    AlertDialog(
        title = {
            Text(text = stringResource(MR.strings.untrusted_extension))
        },
        text = {
            Text(text = stringResource(MR.strings.untrusted_extension_message))
        },
        confirmButton = {
            TextButton(onClick = onClickConfirm) {
                Text(text = stringResource(MR.strings.ext_trust))
            }
        },
        dismissButton = {
            TextButton(onClick = onClickDismiss) {
                Text(text = stringResource(MR.strings.ext_uninstall))
            }
        },
        onDismissRequest = onDismissRequest,
    )
}
