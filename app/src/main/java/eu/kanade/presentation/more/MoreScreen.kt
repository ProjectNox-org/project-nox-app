package eu.kanade.presentation.more

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.GetApp
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.VolunteerActivism
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.model.AppLayoutStyle
import eu.kanade.presentation.layout.LocalAppLayoutStyle
import eu.kanade.presentation.layout.LocalHomeBottomBarPadding
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.presentation.more.settings.widget.TextPreferenceWidget
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.more.DownloadQueueState
import tachiyomi.i18n.MR
import tachiyomi.i18n.app_name
import tachiyomi.i18n.categories
import tachiyomi.i18n.download_queue_summary
import tachiyomi.i18n.downloaded_only_summary
import tachiyomi.i18n.label_data_storage
import tachiyomi.i18n.label_download_queue
import tachiyomi.i18n.label_translation_queue
import tachiyomi.i18n.label_downloaded_only
import tachiyomi.i18n.label_settings
import tachiyomi.i18n.label_stats
import tachiyomi.i18n.more_management
import tachiyomi.i18n.more_quick_modes
import tachiyomi.i18n.more_settings_info
import tachiyomi.i18n.paused
import tachiyomi.i18n.pref_category_about
import tachiyomi.i18n.pref_incognito_mode
import tachiyomi.i18n.pref_incognito_mode_summary
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.label_recent_manga
import tachiyomi.i18n.label_support_us
import tachiyomi.i18n.nox_sync_subtitle
import tachiyomi.i18n.nox_sync_title
import tachiyomi.i18n.support_us_livepix_subtitle

@Composable
fun MoreScreen(
    downloadQueueStateProvider: () -> DownloadQueueState,
    downloadedOnly: Boolean,
    onDownloadedOnlyChange: (Boolean) -> Unit,
    incognitoMode: Boolean,
    onIncognitoModeChange: (Boolean) -> Unit,
    showHistoryEntry: Boolean = false,
    onClickHistory: () -> Unit = {},
    onClickDownloadQueue: () -> Unit,
    onClickTranslationQueue: () -> Unit = {},
    translationQueueSubtitle: String? = null,
    animeDownloadQueueStateProvider: () -> DownloadQueueState,
    onClickAnimeDownloadQueue: () -> Unit,
    onClickCategories: () -> Unit,
    onClickStats: () -> Unit,
    onClickDataAndStorage: () -> Unit,
    onClickNoxSync: () -> Unit = {},
    noxSyncSubtitle: String? = null,
    onClickSettings: () -> Unit,
    onClickSupportUs: () -> Unit = {},
    onClickAbout: () -> Unit,
) {
    val layoutStyle = LocalAppLayoutStyle.current
    val bgActive = LocalNoxBackgroundActive.current
    val downloadQueueState = downloadQueueStateProvider()
    val downloadQueueSubtitle = when (downloadQueueState) {
        DownloadQueueState.Stopped -> null
        is DownloadQueueState.Paused -> {
            val pending = downloadQueueState.pending
            if (pending == 0) {
                stringResource(MR.strings.paused)
            } else {
                "${stringResource(MR.strings.paused)} • ${
                    pluralStringResource(
                        MR.plurals.download_queue_summary,
                        count = pending,
                        pending,
                    )
                }"
            }
        }
        is DownloadQueueState.Downloading -> {
            val pending = downloadQueueState.pending
            pluralStringResource(MR.plurals.download_queue_summary, count = pending, pending)
        }
    }

    val homeBottomBarPadding = LocalHomeBottomBarPadding.current
    Scaffold(
        containerColor = if (bgActive) Color.Transparent else MaterialTheme.colorScheme.background,
    ) { contentPadding ->
        val layoutDirection = LocalLayoutDirection.current
        val topInset = contentPadding.calculateTopPadding()
        val bottomNavInset = contentPadding.calculateBottomPadding()
        val effectiveBottomPadding = maxOf(homeBottomBarPadding, bottomNavInset)
        val bottomClearance = if (homeBottomBarPadding > 0.dp) effectiveBottomPadding + 8.dp else effectiveBottomPadding
        ScrollbarLazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .padding(top = topInset, bottom = bottomClearance)
                .clipToBounds(),
            contentPadding = PaddingValues(
                start = contentPadding.calculateStartPadding(layoutDirection),
                top = 0.dp,
                end = contentPadding.calculateEndPadding(layoutDirection),
                bottom = 16.dp,
            ),
        ) {
            if (layoutStyle != AppLayoutStyle.MIHON) {
                item {
                    NoxMoreLogoHeader(
                        compact = layoutStyle == AppLayoutStyle.TADAMI,
                    )
                }
            }

            when (layoutStyle) {
                AppLayoutStyle.TADAMI -> {
                    item {
                        TadamiMoreGroupCard(title = stringResource(MR.strings.more_quick_modes)) {
                            SwitchPreferenceWidget(
                                title = stringResource(MR.strings.label_downloaded_only),
                                subtitle = stringResource(MR.strings.downloaded_only_summary),
                                icon = Icons.Outlined.CloudOff,
                                checked = downloadedOnly,
                                onCheckedChanged = onDownloadedOnlyChange,
                            )
                            SwitchPreferenceWidget(
                                title = stringResource(MR.strings.pref_incognito_mode),
                                subtitle = stringResource(MR.strings.pref_incognito_mode_summary),
                                icon = ImageVector.vectorResource(R.drawable.ic_glasses_24dp),
                                checked = incognitoMode,
                                onCheckedChanged = onIncognitoModeChange,
                            )
                        }
                    }
                    item {
                        TadamiMoreGroupCard(title = stringResource(MR.strings.more_management)) {
                            if (showHistoryEntry) {
                                TextPreferenceWidget(
                                    title = stringResource(MR.strings.label_recent_manga),
                                    icon = Icons.Outlined.History,
                                    onPreferenceClick = onClickHistory,
                                )
                            }
                            TextPreferenceWidget(
                                title = stringResource(MR.strings.label_download_queue),
                                subtitle = downloadQueueSubtitle,
                                icon = Icons.Outlined.GetApp,
                                onPreferenceClick = onClickDownloadQueue,
                            )
                            TextPreferenceWidget(
                                title = stringResource(MR.strings.label_translation_queue),
                                subtitle = translationQueueSubtitle,
                                icon = Icons.Outlined.Translate,
                                onPreferenceClick = onClickTranslationQueue,
                            )
                            TextPreferenceWidget(
                                title = stringResource(MR.strings.categories),
                                icon = Icons.AutoMirrored.Outlined.Label,
                                onPreferenceClick = onClickCategories,
                            )
                            TextPreferenceWidget(
                                title = stringResource(MR.strings.label_stats),
                                icon = Icons.Outlined.QueryStats,
                                onPreferenceClick = onClickStats,
                            )
                            TextPreferenceWidget(
                                title = stringResource(MR.strings.label_data_storage),
                                icon = Icons.Outlined.Storage,
                                onPreferenceClick = onClickDataAndStorage,
                            )
                            TextPreferenceWidget(
                                title = stringResource(MR.strings.nox_sync_title),
                                subtitle = noxSyncSubtitle ?: stringResource(MR.strings.nox_sync_subtitle),
                                icon = Icons.Outlined.Sync,
                                onPreferenceClick = onClickNoxSync,
                            )
                        }
                    }
                    item {
                        TadamiMoreGroupCard(title = stringResource(MR.strings.more_settings_info)) {
                            TextPreferenceWidget(
                                title = stringResource(MR.strings.label_settings),
                                icon = Icons.Outlined.Settings,
                                onPreferenceClick = onClickSettings,
                            )
                            TextPreferenceWidget(
                                title = stringResource(MR.strings.label_support_us),
                                subtitle = stringResource(MR.strings.support_us_livepix_subtitle),
                                icon = Icons.Outlined.VolunteerActivism,
                                onPreferenceClick = onClickSupportUs,
                            )
                            TextPreferenceWidget(
                                title = stringResource(MR.strings.pref_category_about),
                                icon = Icons.Outlined.Info,
                                onPreferenceClick = onClickAbout,
                            )
                        }
                    }
                }
                else -> {
                    // Nox (Default), Komikku, Mihon, and Yōkai full More screen
                    item {
                        SwitchPreferenceWidget(
                            title = stringResource(MR.strings.label_downloaded_only),
                            subtitle = stringResource(MR.strings.downloaded_only_summary),
                            icon = Icons.Outlined.CloudOff,
                            checked = downloadedOnly,
                            onCheckedChanged = onDownloadedOnlyChange,
                        )
                    }
                    item {
                        SwitchPreferenceWidget(
                            title = stringResource(MR.strings.pref_incognito_mode),
                            subtitle = stringResource(MR.strings.pref_incognito_mode_summary),
                            icon = ImageVector.vectorResource(R.drawable.ic_glasses_24dp),
                            checked = incognitoMode,
                            onCheckedChanged = onIncognitoModeChange,
                        )
                    }

                    if (layoutStyle != AppLayoutStyle.MIHON) {
                        item {
                            MoreGroupDivider(fullWidth = layoutStyle == AppLayoutStyle.KOMIKKU)
                        }
                    }

                    if (showHistoryEntry) {
                        item {
                            TextPreferenceWidget(
                                title = stringResource(MR.strings.label_recent_manga),
                                icon = Icons.Outlined.History,
                                onPreferenceClick = onClickHistory,
                            )
                        }
                    }
                    item {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.label_download_queue),
                            subtitle = downloadQueueSubtitle,
                            icon = Icons.Outlined.GetApp,
                            onPreferenceClick = onClickDownloadQueue,
                        )
                    }
                    item {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.label_translation_queue),
                            subtitle = translationQueueSubtitle,
                            icon = Icons.Outlined.Translate,
                            onPreferenceClick = onClickTranslationQueue,
                        )
                    }
                    item {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.categories),
                            icon = Icons.AutoMirrored.Outlined.Label,
                            onPreferenceClick = onClickCategories,
                        )
                    }
                    item {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.label_stats),
                            icon = Icons.Outlined.QueryStats,
                            onPreferenceClick = onClickStats,
                        )
                    }
                    item {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.label_data_storage),
                            icon = Icons.Outlined.Storage,
                            onPreferenceClick = onClickDataAndStorage,
                        )
                    }
                    item {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.nox_sync_title),
                            subtitle = noxSyncSubtitle ?: stringResource(MR.strings.nox_sync_subtitle),
                            icon = Icons.Outlined.Sync,
                            onPreferenceClick = onClickNoxSync,
                        )
                    }

                    if (layoutStyle != AppLayoutStyle.MIHON) {
                        item {
                            MoreGroupDivider(fullWidth = layoutStyle == AppLayoutStyle.KOMIKKU)
                        }
                    }

                    item {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.label_settings),
                            icon = Icons.Outlined.Settings,
                            onPreferenceClick = onClickSettings,
                        )
                    }
                    item {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.label_support_us),
                            subtitle = stringResource(MR.strings.support_us_livepix_subtitle),
                            icon = Icons.Outlined.VolunteerActivism,
                            onPreferenceClick = onClickSupportUs,
                        )
                    }
                    item {
                        TextPreferenceWidget(
                            title = stringResource(MR.strings.pref_category_about),
                            icon = Icons.Outlined.Info,
                            onPreferenceClick = onClickAbout,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NoxMoreLogoHeader(compact: Boolean = false) {
    val isShortScreen = LocalConfiguration.current.screenHeightDp < 700
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                top = when {
                    isShortScreen -> 6.dp
                    compact -> 16.dp
                    else -> 24.dp
                },
                bottom = if (isShortScreen) 4.dp else 14.dp,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (isShortScreen) 4.dp else 8.dp),
    ) {
        Box(
            modifier = Modifier
                .size(
                    when {
                        isShortScreen -> 52.dp
                        compact -> 68.dp
                        else -> 80.dp
                    },
                )
                .clip(CircleShape),
            contentAlignment = Alignment.Center,
        ) {
            Image(
                painter = painterResource(R.drawable.ic_nox_large),
                contentDescription = stringResource(MR.strings.app_name),
                contentScale = ContentScale.Crop,
                modifier = Modifier.matchParentSize(),
            )
        }
        Text(
            text = stringResource(MR.strings.app_name),
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            color = MaterialTheme.colorScheme.onBackground,
        )
        Surface(
            shape = CircleShape,
            color = if (isDark) {
                MaterialTheme.colorScheme.tertiaryContainer.copy(alpha = 0.75f)
            } else {
                MaterialTheme.colorScheme.primaryContainer
            },
            border = BorderStroke(
                1.dp,
                if (isDark) {
                    MaterialTheme.colorScheme.tertiary.copy(alpha = 0.5f)
                } else {
                    MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)
                },
            ),
        ) {
            Text(
                text = "v${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.labelSmall,
                fontWeight = FontWeight.SemiBold,
                color = if (isDark) {
                    MaterialTheme.colorScheme.tertiary
                } else {
                    MaterialTheme.colorScheme.onPrimaryContainer
                },
                modifier = Modifier.padding(horizontal = 10.dp, vertical = 3.dp),
            )
        }
        HorizontalDivider(
            modifier = Modifier.padding(top = if (isShortScreen) 2.dp else 6.dp),
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
        )
    }
}

@Composable
private fun MoreGroupDivider(fullWidth: Boolean) {
    HorizontalDivider(
        modifier = Modifier.padding(
            horizontal = if (fullWidth) 0.dp else 16.dp,
            vertical = 4.dp,
        ),
        color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
    )
}

@Composable
private fun TadamiMoreGroupCard(
    title: String,
    content: @Composable () -> Unit,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Text(
            text = title,
            style = MaterialTheme.typography.labelMedium,
            color = if (MaterialTheme.colorScheme.surface.luminance() < 0.5f) {
                MaterialTheme.colorScheme.tertiary
            } else {
                MaterialTheme.colorScheme.primary
            },
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(start = 6.dp, bottom = 6.dp),
        )
        val glassEnabled = tachiyomi.presentation.core.components.material.LocalGlassEnabled.current
        Surface(
            shape = RoundedCornerShape(18.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (glassEnabled) 0.72f else 0.88f),
            border = BorderStroke(
                1.dp,
                if (glassEnabled) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f)
                },
            ),
            modifier = Modifier.fillMaxWidth(),
        ) {
            Column {
                content()
            }
        }
    }
}
