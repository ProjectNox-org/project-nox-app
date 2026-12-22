package eu.kanade.tachiyomi.ui.browse.anime

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.browse.components.BatchInstallActionBar
import eu.kanade.presentation.browse.components.BatchInstallConfirmDialog
import eu.kanade.presentation.browse.components.BatchInstallProgressBanner
import eu.kanade.presentation.browse.components.BatchInstallSummaryDialog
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
import tachiyomi.i18n.action_filter
import tachiyomi.i18n.ext_confirm_remove
import tachiyomi.i18n.ext_remove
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
    var showBatchConfirm by remember { mutableStateOf(false) }
    var privateExtensionToUninstall by remember { mutableStateOf<Extension?>(null) }
    val availableCount = remember(state.items) {
        state.items.values.flatten()
            .map { it.extension }
            .filterIsInstance<Extension.Available>()
            .distinctBy { it.pkgName }
            .size
    }

    return TabContent(
        titleRes = MR.strings.label_extensions,
        badgeNumber = state.updates.takeIf { it > 0 },
        searchEnabled = false,
        actions = listOf(
            AppBar.OverflowAction(
                title = stringResource(MR.strings.action_filter),
                onClick = {
                    navigator.push(
                        ExtensionFilterScreen(eu.kanade.tachiyomi.ui.browse.extension.ExtensionFilterType.ANIME),
                    )
                },
            ),
            AppBar.OverflowAction(
                title = stringResource(MR.strings.extensionStores),
                onClick = { navigator.push(ExtensionStoresScreen()) },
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
                } else if (!state.isLoading && availableCount > 0) {
                    BatchInstallActionBar(
                        availableCount = availableCount,
                        isRunning = false,
                        onClickInstallAll = { showBatchConfirm = true },
                        modifier = Modifier.padding(
                            top = contentPadding.calculateTopPadding() + 4.dp,
                            start = contentPadding.calculateStartPadding(layoutDirection),
                            end = contentPadding.calculateEndPadding(layoutDirection),
                        ),
                    )
                }
                val innerPadding = if (activeProgress != null || (!state.isLoading && availableCount > 0)) {
                    PaddingValues(
                        start = contentPadding.calculateStartPadding(layoutDirection),
                        end = contentPadding.calculateEndPadding(layoutDirection),
                        bottom = contentPadding.calculateBottomPadding(),
                    )
                } else {
                    contentPadding
                }

                ExtensionScreen(
                    state = state,
                    contentPadding = innerPadding,
                searchQuery = state.searchQuery,
                onChangeSearchQuery = extensionsViewModel::search,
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

            if (showBatchConfirm) {
                BatchInstallConfirmDialog(
                    count = availableCount,
                    onConfirm = {
                        extensionsViewModel.installAllVisibleExtensions(batchInstallConcurrencyLimit(context))
                    },
                    onDismiss = { showBatchConfirm = false },
                )
            }
            batchSummary?.let { summary ->
                BatchInstallSummaryDialog(
                    summary = summary,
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
