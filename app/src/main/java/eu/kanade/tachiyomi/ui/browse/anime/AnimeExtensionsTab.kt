package eu.kanade.tachiyomi.ui.browse.anime

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.browse.components.BatchInstallLanguageSheet
import eu.kanade.presentation.browse.components.BatchInstallProgressBanner
import eu.kanade.presentation.browse.components.BatchInstallSummaryDialog
import eu.kanade.presentation.browse.components.BatchUninstallConfirmDialog
import eu.kanade.presentation.browse.components.ExternalRepoManagerDialog
import eu.kanade.presentation.browse.components.batchInstallConcurrencyLimit
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.browse.ExtensionScreen
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabContent
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionFilterScreen
import eu.kanade.tachiyomi.ui.browse.extension.details.ExtensionDetailsScreen
import eu.kanade.tachiyomi.ui.webview.WebViewScreen
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_clear
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.browse_all_label
import tachiyomi.i18n.browse_media_anime
import tachiyomi.i18n.ext_confirm_remove
import tachiyomi.i18n.ext_external_menu
import tachiyomi.i18n.ext_install_all_menu
import tachiyomi.i18n.ext_multiselect_count
import tachiyomi.i18n.ext_multiselect_enter
import tachiyomi.i18n.ext_multiselect_exit
import tachiyomi.i18n.ext_multiselect_install_count
import tachiyomi.i18n.ext_multiselect_uninstall_count
import tachiyomi.i18n.ext_multiselect_update_count
import tachiyomi.i18n.ext_remove
import tachiyomi.i18n.ext_sig_conflict_body
import tachiyomi.i18n.ext_sig_conflict_dev
import tachiyomi.i18n.ext_sig_conflict_diff
import tachiyomi.i18n.ext_sig_conflict_title
import tachiyomi.i18n.ext_understood
import tachiyomi.i18n.ext_uninstall_all_menu
import tachiyomi.i18n.ext_uninstall_obsolete
import tachiyomi.i18n.ext_uninstall_obsolete_count
import tachiyomi.i18n.ext_uninstall_obsolete_title
import tachiyomi.i18n.ext_uninstall_selected_title
import tachiyomi.i18n.extensionStores
import tachiyomi.i18n.label_extensions
import tachiyomi.i18n.remove_private_extension_message
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun animeExtensionsTab(
    extensionsViewModel: AnimeExtensionsViewModel,
): TabContent {
    val navigator = LocalNavigator.currentOrThrow
    val context = LocalContext.current

    val state by extensionsViewModel.state.collectAsState()
    val batchProgress by extensionsViewModel.batchProgress.collectAsState()
    val batchSummary by extensionsViewModel.batchSummary.collectAsState()
    val installedCount by extensionsViewModel.installedCategoryCount.collectAsState()
    val obsoleteCount by extensionsViewModel.obsoleteCategoryCount.collectAsState()
    val selectionMode by extensionsViewModel.selectionMode.collectAsState()
    val selectedPkgNames by extensionsViewModel.selectedPkgNames.collectAsState()
    var showBatchSheet by remember { mutableStateOf(false) }
    var showUninstallAllConfirm by remember { mutableStateOf(false) }
    var showUninstallObsoleteConfirm by remember { mutableStateOf(false) }
    var showUninstallSelectedConfirm by remember { mutableStateOf(false) }
    var showExternalRepoDialog by remember { mutableStateOf(false) }
    var privateExtensionToUninstall by remember { mutableStateOf<Extension?>(null) }

    return TabContent(
        titleRes = MR.strings.label_extensions,
        badgeNumber = state.updates.takeIf { it > 0 },
        searchEnabled = false,
        actions = listOf(
            AppBar.OverflowAction(
                title = stringResource(MR.strings.extensionStores),
                onClick = { navigator.push(ExtensionStoresScreen()) },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.action_filter),
                onClick = {
                    navigator.push(
                        ExtensionFilterScreen(eu.kanade.tachiyomi.ui.browse.extension.ExtensionFilterType.ANIME),
                    )
                },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.ext_install_all_menu),
                enabled = batchProgress == null,
                onClick = { showBatchSheet = true },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.ext_uninstall_all_menu),
                enabled = installedCount > 0 && batchProgress == null,
                onClick = { showUninstallAllConfirm = true },
            ),
            AppBar.OverflowAction(
                title = if (obsoleteCount > 0) stringResource(MR.strings.ext_uninstall_obsolete_count, obsoleteCount) else stringResource(MR.strings.ext_uninstall_obsolete),
                enabled = obsoleteCount > 0 && batchProgress == null,
                onClick = { showUninstallObsoleteConfirm = true },
            ),
            AppBar.OverflowAction(
                title = if (selectionMode) stringResource(MR.strings.ext_multiselect_exit) else stringResource(MR.strings.ext_multiselect_enter),
                onClick = { extensionsViewModel.toggleSelectionMode() },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.ext_external_menu),
                onClick = { showExternalRepoDialog = true },
            ),
        ),
        content = { contentPadding, _ ->
            val layoutDirection = LocalLayoutDirection.current
            val isBrowseTabActive = cafe.adriel.voyager.navigator.tab.LocalTabNavigator.current.current.key ==
                eu.kanade.tachiyomi.ui.browse.BrowseTab.key
            BackHandler(enabled = isBrowseTabActive && state.searchQuery != null) {
                extensionsViewModel.search(null)
            }

            Column {
                val activeProgress = batchProgress
                if (activeProgress != null) {
                    BatchInstallProgressBanner(
                        progress = activeProgress,
                        onCancel = extensionsViewModel::cancelBatchInstall,
                        modifier = Modifier.padding(
                            top = contentPadding.calculateTopPadding() + 4.dp,
                            start = contentPadding.calculateStartPadding(layoutDirection),
                            end = contentPadding.calculateEndPadding(layoutDirection),
                        ),
                    )
                }
                val innerPadding = if (activeProgress != null) {
                    PaddingValues(
                        start = contentPadding.calculateStartPadding(layoutDirection),
                        end = contentPadding.calculateEndPadding(layoutDirection),
                        bottom = contentPadding.calculateBottomPadding(),
                    )
                } else {
                    contentPadding
                }

                if (selectionMode) {
                    val allItems = state.items.values.flatten().map { it.extension }
                    val selAvail = allItems.count { it is Extension.Available && it.pkgName in selectedPkgNames }
                    val selUpd = allItems.count { it is Extension.Installed && it.hasUpdate && it.pkgName in selectedPkgNames }
                    val selRem = allItems.count { (it is Extension.Installed || it is Extension.Untrusted) && it.pkgName in selectedPkgNames }
                    Surface(
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 4.dp),
                        shape = MaterialTheme.shapes.medium,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(stringResource(MR.strings.ext_multiselect_count, selectedPkgNames.size), style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f))
                            TextButton(onClick = extensionsViewModel::selectAllVisible) { Text(stringResource(MR.strings.browse_all_label)) }
                            if (selAvail > 0) {
                                Button(onClick = { extensionsViewModel.installSelectedExtensions(batchInstallConcurrencyLimit(context)) }) {
                                    Text(stringResource(MR.strings.ext_multiselect_install_count, selAvail))
                                }
                            }
                            if (selUpd > 0) {
                                Button(onClick = { extensionsViewModel.updateSelectedExtensions(batchInstallConcurrencyLimit(context)) }) {
                                    Text(stringResource(MR.strings.ext_multiselect_update_count, selUpd))
                                }
                            }
                            if (selRem > 0) {
                                TextButton(onClick = { showUninstallSelectedConfirm = true }) {
                                    Text(stringResource(MR.strings.ext_multiselect_uninstall_count, selRem), color = MaterialTheme.colorScheme.error)
                                }
                            }
                            TextButton(onClick = extensionsViewModel::clearSelection) { Text(stringResource(MR.strings.action_clear)) }
                        }
                    }
                }
                ExtensionScreen(
                    state = state,
                    contentPadding = innerPadding,
                    searchQuery = state.searchQuery,
                    onChangeSearchQuery = extensionsViewModel::search,
                    selectionMode = selectionMode,
                    selectedPkgs = selectedPkgNames,
                    onToggleSelect = extensionsViewModel::toggleSelect,
                onLongClickItem = { extension ->
                    when (extension) {
                        is Extension.Available -> extensionsViewModel.installExtension(extension)
                        else -> {
                            if (context.isPackageInstalled(extension.pkgName)) {
                                extensionsViewModel.uninstallExtension(extension)
                            } else {
                                privateExtensionToUninstall = extension
                            }
                        }
                    }
                },
                onClickItemCancel = extensionsViewModel::cancelInstallUpdateExtension,
                onClickUpdateAll = extensionsViewModel::updateAllExtensions,
                onOpenWebView = { extension ->
                    extension.sources.getOrNull(0)?.let {
                        navigator.push(
                            WebViewScreen(
                                url = it.baseUrl,
                                initialTitle = it.name,
                                sourceId = it.id,
                            ),
                        )
                    }
                },
                onInstallExtension = extensionsViewModel::installExtension,
                onOpenExtension = { navigator.push(ExtensionDetailsScreen(it.pkgName)) },
                onTrustExtension = { extensionsViewModel.trustExtension(it) },
                onUninstallExtension = { extensionsViewModel.uninstallExtension(it) },
                onUpdateExtension = extensionsViewModel::updateExtension,
                onRefresh = extensionsViewModel::findAvailableExtensions,
                onSelectRepo = extensionsViewModel::selectRepo,
                onToggleGroupByRepo = extensionsViewModel::toggleGroupByRepo,
            )
            }

            if (showExternalRepoDialog) {
                ExternalRepoManagerDialog(
                    onOpenAniyomiStores = { _ -> navigator.push(ExtensionStoresScreen()) },
                    onDismiss = { showExternalRepoDialog = false },
                )
            }

            if (showBatchSheet) {
                val languageGroups = remember(state.items, context) {
                    extensionsViewModel.availableLanguageGroups(context)
                }
                BatchInstallLanguageSheet(
                    languageGroups = languageGroups,
                    onConfirmLanguages = { langs ->
                        extensionsViewModel.installExtensionsByLanguages(langs, batchInstallConcurrencyLimit(context))
                    },
                    onDismiss = { showBatchSheet = false },
                )
            }
            val animeLabel = stringResource(MR.strings.browse_media_anime)
            if (showUninstallAllConfirm) {
                BatchUninstallConfirmDialog(
                    categoryLabel = animeLabel,
                    count = installedCount,
                    onConfirm = extensionsViewModel::uninstallAllCategoryExtensions,
                    onDismiss = { showUninstallAllConfirm = false },
                )
            }
            if (showUninstallObsoleteConfirm) {
                BatchUninstallConfirmDialog(
                    categoryLabel = animeLabel,
                    count = obsoleteCount,
                    titleOverride = stringResource(MR.strings.ext_uninstall_obsolete_title),
                    onConfirm = extensionsViewModel::uninstallObsoleteExtensions,
                    onDismiss = { showUninstallObsoleteConfirm = false },
                )
            }
            if (showUninstallSelectedConfirm) {
                val selCount = selectedPkgNames.size
                BatchUninstallConfirmDialog(
                    categoryLabel = animeLabel,
                    count = selCount,
                    titleOverride = stringResource(MR.strings.ext_uninstall_selected_title),
                    onConfirm = extensionsViewModel::uninstallSelectedExtensions,
                    onDismiss = { showUninstallSelectedConfirm = false },
                )
            }
            batchSummary?.let { summary ->
                BatchInstallSummaryDialog(
                    summary = summary,
                    onRetryFailed = {
                        extensionsViewModel.retryFailedBatchInstall(batchInstallConcurrencyLimit(context))
                    },
                    onDismiss = extensionsViewModel::dismissBatchSummary,
                )
            }

            privateExtensionToUninstall?.let { extension ->
                ExtensionUninstallConfirmation(
                    extensionName = extension.name,
                    onClickConfirm = {
                        extensionsViewModel.uninstallExtension(extension)
                    },
                    onDismissRequest = {
                        privateExtensionToUninstall = null
                    },
                )
            }

            state.signatureConflict?.let { conflict ->
                val installedKind = if (conflict.installedIsDebuggable) {
                    stringResource(MR.strings.ext_sig_conflict_dev)
                } else {
                    stringResource(MR.strings.ext_sig_conflict_diff)
                }
                AlertDialog(
                    onDismissRequest = extensionsViewModel::dismissSignatureConflict,
                    title = { Text(text = stringResource(MR.strings.ext_sig_conflict_title)) },
                    text = {
                        Text(
                            text = stringResource(
                                MR.strings.ext_sig_conflict_body,
                                installedKind,
                                conflict.extensionName,
                                conflict.targetRepoName,
                            ),
                        )
                    },
                    confirmButton = {
                        TextButton(onClick = extensionsViewModel::dismissSignatureConflict) {
                            Text(text = stringResource(MR.strings.ext_understood))
                        }
                    },
                )
            }
        },
    )
}

@Composable
private fun ExtensionUninstallConfirmation(
    extensionName: String,
    onClickConfirm: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    AlertDialog(
        title = {
            Text(text = stringResource(MR.strings.ext_confirm_remove))
        },
        text = {
            Text(text = stringResource(MR.strings.remove_private_extension_message, extensionName))
        },
        confirmButton = {
            TextButton(
                onClick = {
                    onClickConfirm()
                    onDismissRequest()
                },
            ) {
                Text(text = stringResource(MR.strings.ext_remove))
            }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(text = stringResource(MR.strings.action_cancel))
            }
        },
        onDismissRequest = onDismissRequest,
    )
}
