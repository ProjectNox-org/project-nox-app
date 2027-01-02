package eu.kanade.presentation.browse

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PushPin
import androidx.compose.material.icons.outlined.CloudQueue
import androidx.compose.material.icons.outlined.FilterList
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material.icons.outlined.PushPin
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import eu.kanade.domain.source.interactor.HiddenSourcesSummary
import eu.kanade.presentation.browse.components.BaseSourceItem
import eu.kanade.presentation.components.SourcesSearchBox
import eu.kanade.tachiyomi.ui.browse.source.SourcesViewModel
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceViewModel.Listing
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Source
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_disable
import tachiyomi.i18n.action_pin
import tachiyomi.i18n.action_search_for_source
import tachiyomi.i18n.action_unpin
import tachiyomi.i18n.browse_content_preferences
import tachiyomi.i18n.browse_content_short
import tachiyomi.i18n.browse_filters_short
import tachiyomi.i18n.browse_hidden_by_disabled
import tachiyomi.i18n.browse_hidden_by_filters_total
import tachiyomi.i18n.browse_hidden_by_lang
import tachiyomi.i18n.browse_hidden_part_rating
import tachiyomi.i18n.browse_hidden_sources_all_msg
import tachiyomi.i18n.browse_hidden_sources_rating_msg
import tachiyomi.i18n.browse_hidden_sources_title
import tachiyomi.i18n.browse_local_folder
import tachiyomi.i18n.browse_local_offline_subtitle
import tachiyomi.i18n.browse_review_filters
import tachiyomi.i18n.browse_settings_short
import tachiyomi.i18n.browse_telegram_cloud
import tachiyomi.i18n.browse_telegram_connect
import tachiyomi.i18n.browse_telegram_connected
import tachiyomi.i18n.latest
import tachiyomi.i18n.no_results_found
import tachiyomi.i18n.source_empty_screen
import tachiyomi.presentation.core.components.ScrollbarLazyColumn
import tachiyomi.presentation.core.components.material.SECONDARY_ALPHA
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.components.material.topSmallPaddingValues
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.theme.header
import tachiyomi.presentation.core.util.plus
import tachiyomi.source.local.isLocal

@Composable
fun SourcesScreen(
    state: SourcesViewModel.State,
    contentPadding: PaddingValues,
    onClickItem: (Source, Listing) -> Unit,
    onClickPin: (Source) -> Unit,
    onLongClickItem: (Source) -> Unit,
    onChangeSearchQuery: (String?) -> Unit = {},
    onOpenFilters: () -> Unit = {},
    onOpenContentSettings: () -> Unit = {},
    onOpenLocal: (() -> Unit)? = null,
    onOpenTelegram: (() -> Unit)? = null,
    localSubtitle: String = "",
    telegramConnected: Boolean = false,
) {
    val layoutDirection = LocalLayoutDirection.current
    Column(
        modifier = Modifier
            .fillMaxSize()
            .padding(
                start = contentPadding.calculateStartPadding(layoutDirection),
                top = contentPadding.calculateTopPadding(),
                end = contentPadding.calculateEndPadding(layoutDirection),
            ),
    ) {
        when {
            state.isLoading -> LoadingScreen(
                Modifier
                    .weight(1f)
                    .padding(bottom = contentPadding.calculateBottomPadding()),
            )
            state.searchQuery.isNullOrBlank() && state.isEmpty && state.hiddenSummary.totalHidden > 0 -> {
                HiddenSourcesEmptyState(
                    hiddenSummary = state.hiddenSummary,
                    onOpenFilters = onOpenFilters,
                    onOpenContentSettings = onOpenContentSettings,
                    modifier = Modifier
                        .weight(1f)
                        .padding(bottom = contentPadding.calculateBottomPadding()),
                )
            }
            state.searchQuery.isNullOrBlank() && state.isEmpty -> EmptyScreen(
                stringRes = MR.strings.source_empty_screen,
                modifier = Modifier
                    .weight(1f)
                    .padding(bottom = contentPadding.calculateBottomPadding()),
            )
            else -> {
                SourcesSearchBox(
                    searchQuery = state.searchQuery,
                    onChangeSearchQuery = onChangeSearchQuery,
                    placeholderText = stringResource(MR.strings.action_search_for_source),
                    modifier = Modifier.padding(
                        horizontal = MaterialTheme.padding.medium,
                        vertical = MaterialTheme.padding.small,
                    ),
                )

                if (state.hiddenSummary.totalHidden > 0) {
                    HiddenSourcesNoticeBanner(
                        hiddenSummary = state.hiddenSummary,
                        onOpenFilters = onOpenFilters,
                        onOpenContentSettings = onOpenContentSettings,
                        modifier = Modifier.padding(
                            horizontal = MaterialTheme.padding.medium,
                            vertical = 4.dp,
                        ),
                    )
                }

                if (state.isEmpty) {
                    EmptyScreen(
                        stringRes = MR.strings.no_results_found,
                        modifier = Modifier
                            .weight(1f)
                            .padding(bottom = contentPadding.calculateBottomPadding()),
                    )
                } else {
                    ScrollbarLazyColumn(
                        modifier = Modifier.weight(1f),
                        contentPadding = PaddingValues(bottom = contentPadding.calculateBottomPadding()) +
                            topSmallPaddingValues,
                    ) {
                        items(
                            items = state.items,
                            contentType = {
                                when (it) {
                                    is SourceUiModel.Header -> "header"
                                    is SourceUiModel.Item -> "item"
                                }
                            },
                            key = {
                                when (it) {
                                    is SourceUiModel.Header -> "header-${it.language}"
                                    is SourceUiModel.Item -> "source-${it.source.id}-${it.source.key()}"
                                }
                            },
                        ) { model ->
                            when (model) {
                                is SourceUiModel.Header -> {
                                    SourceHeader(
                                        modifier = Modifier.animateItem(),
                                        language = model.language,
                                    )
                                }
                                is SourceUiModel.Item -> SourceItem(
                                    modifier = Modifier.animateItem(),
                                    source = model.source,
                                    onClickItem = onClickItem,
                                    onLongClickItem = onLongClickItem,
                                    onClickPin = onClickPin,
                                )
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SourceHeader(
    language: String,
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    Text(
        text = LocaleHelper.getSourceDisplayName(language, context),
        modifier = modifier
            .padding(horizontal = MaterialTheme.padding.medium, vertical = MaterialTheme.padding.small),
        style = MaterialTheme.typography.header,
    )
}

@Composable
private fun SourceItem(
    source: Source,
    onClickItem: (Source, Listing) -> Unit,
    onLongClickItem: (Source) -> Unit,
    onClickPin: (Source) -> Unit,
    modifier: Modifier = Modifier,
) {
    BaseSourceItem(
        modifier = modifier,
        source = source,
        onClickItem = { onClickItem(source, Listing.Popular) },
        onLongClickItem = { onLongClickItem(source) },
        action = {
            if (source.supportsLatest) {
                TextButton(onClick = { onClickItem(source, Listing.Latest) }) {
                    Text(
                        text = stringResource(MR.strings.latest),
                        style = LocalTextStyle.current.copy(
                            color = MaterialTheme.colorScheme.primary,
                        ),
                    )
                }
            }
            SourcePinButton(
                isPinned = Pin.Pinned in source.pin,
                onClick = { onClickPin(source) },
            )
        },
    )
}

@Composable
private fun SourcePinButton(
    isPinned: Boolean,
    onClick: () -> Unit,
) {
    val icon = if (isPinned) Icons.Filled.PushPin else Icons.Outlined.PushPin
    val tint = if (isPinned) {
        MaterialTheme.colorScheme.tertiary
    } else {
        MaterialTheme.colorScheme.onBackground.copy(
            alpha = SECONDARY_ALPHA,
        )
    }
    val description = if (isPinned) MR.strings.action_unpin else MR.strings.action_pin
    IconButton(onClick = onClick) {
        Icon(
            imageVector = icon,
            tint = tint,
            contentDescription = stringResource(description),
        )
    }
}

@Composable
fun SourceOptionsDialog(
    source: Source,
    onClickPin: () -> Unit,
    onClickDisable: () -> Unit,
    onDismiss: () -> Unit,
) {
    AlertDialog(
        title = {
            Text(text = source.visualName)
        },
        text = {
            Column {
                val textId = if (Pin.Pinned in source.pin) MR.strings.action_unpin else MR.strings.action_pin
                Text(
                    text = stringResource(textId),
                    modifier = Modifier
                        .clickable(onClick = onClickPin)
                        .fillMaxWidth()
                        .padding(vertical = 16.dp),
                )
                if (!source.isLocal()) {
                    Text(
                        text = stringResource(MR.strings.action_disable),
                        modifier = Modifier
                            .clickable(onClick = onClickDisable)
                            .fillMaxWidth()
                            .padding(vertical = 16.dp),
                    )
                }
            }
        },
        onDismissRequest = onDismiss,
        confirmButton = {},
    )
}

sealed interface SourceUiModel {
    data class Item(val source: Source) : SourceUiModel
    data class Header(val language: String) : SourceUiModel
}

@Composable
private fun hiddenSourcesMessage(summary: HiddenSourcesSummary): String {
    val parts = buildList {
        if (summary.byLanguage > 0) {
            add(pluralStringResource(MR.plurals.browse_hidden_by_lang, summary.byLanguage, summary.byLanguage))
        }
        if (summary.byDisabled > 0) {
            add(pluralStringResource(MR.plurals.browse_hidden_by_disabled, summary.byDisabled, summary.byDisabled))
        }
        if (summary.byContentRating > 0) {
            // Preserve privacy: never display adult source names or details in SAFE mode.
            add(stringResource(MR.strings.browse_hidden_part_rating))
        }
    }
    val joined = parts.joinToString(", ")
    return when {
        summary.hasFilterHidden && summary.byContentRating > 0 ->
            stringResource(MR.strings.browse_hidden_sources_all_msg, joined)
        summary.hasFilterHidden ->
            pluralStringResource(MR.plurals.browse_hidden_by_filters_total, summary.byFilters, summary.byFilters, joined)
        else ->
            stringResource(MR.strings.browse_hidden_sources_rating_msg)
    }
}

@Composable
private fun HiddenSourcesNoticeBanner(
    hiddenSummary: HiddenSourcesSummary,
    onOpenFilters: () -> Unit,
    onOpenContentSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Icon(
                imageVector = if (hiddenSummary.hasFilterHidden) {
                    Icons.Outlined.FilterList
                } else {
                    Icons.Outlined.VisibilityOff
                },
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
            Text(
                text = hiddenSourcesMessage(hiddenSummary),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.weight(1f),
            )
            if (hiddenSummary.hasFilterHidden) {
                TextButton(onClick = onOpenFilters) {
                    Text(text = stringResource(MR.strings.browse_filters_short))
                }
            }
            if (hiddenSummary.byContentRating > 0) {
                TextButton(onClick = onOpenContentSettings) {
                    Text(text = stringResource(MR.strings.browse_settings_short))
                }
            }
        }
    }
}

@Composable
fun PermanentLocalAndTelegramRow(
    localSubtitle: String,
    telegramConnected: Boolean,
    onOpenLocal: (() -> Unit)?,
    onOpenTelegram: (() -> Unit)?,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        if (onOpenLocal != null) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenLocal),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.Folder,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(MR.strings.browse_local_folder),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                        )
                        Text(
                            text = localSubtitle.ifBlank { stringResource(MR.strings.browse_local_offline_subtitle) },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
        if (onOpenTelegram != null) {
            Surface(
                shape = RoundedCornerShape(14.dp),
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f)),
                modifier = Modifier
                    .weight(1f)
                    .clickable(onClick = onOpenTelegram),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Icon(
                        imageVector = Icons.Outlined.CloudQueue,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(20.dp),
                    )
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = stringResource(MR.strings.browse_telegram_cloud),
                            style = MaterialTheme.typography.titleSmall,
                            maxLines = 1,
                        )
                        Text(
                            text = stringResource(
                                if (telegramConnected) MR.strings.browse_telegram_connected else MR.strings.browse_telegram_connect,
                            ),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun HiddenSourcesEmptyState(
    hiddenSummary: HiddenSourcesSummary,
    onOpenFilters: () -> Unit,
    onOpenContentSettings: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 24.dp),
        verticalArrangement = Arrangement.Center,
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(
            imageVector = if (hiddenSummary.hasFilterHidden) {
                Icons.Outlined.FilterList
            } else {
                Icons.Outlined.VisibilityOff
            },
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(48.dp),
        )
        Spacer(modifier = Modifier.height(12.dp))
        Text(
            text = stringResource(MR.strings.browse_hidden_sources_title),
            style = MaterialTheme.typography.titleMedium,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(6.dp))
        Text(
            text = hiddenSourcesMessage(hiddenSummary),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(16.dp))
        Row(
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            if (hiddenSummary.hasFilterHidden) {
                Button(onClick = onOpenFilters) {
                    Text(text = stringResource(MR.strings.browse_review_filters))
                }
            }
            if (hiddenSummary.byContentRating > 0) {
                if (hiddenSummary.hasFilterHidden) {
                    OutlinedButton(onClick = onOpenContentSettings) {
                        Text(text = stringResource(MR.strings.browse_content_short))
                    }
                } else {
                    Button(onClick = onOpenContentSettings) {
                        Text(text = stringResource(MR.strings.browse_content_preferences))
                    }
                }
            }
        }
    }
}
