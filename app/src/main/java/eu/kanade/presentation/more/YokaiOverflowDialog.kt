package eu.kanade.presentation.more

import androidx.compose.foundation.Image
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Label
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.GetApp
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.QueryStats
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.VolunteerActivism
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import tachiyomi.presentation.core.components.noxSwitchColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.vectorResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.R
import tachiyomi.i18n.MR
import tachiyomi.i18n.app_name
import tachiyomi.i18n.categories
import tachiyomi.i18n.label_data_storage
import tachiyomi.i18n.label_download_queue
import tachiyomi.i18n.label_downloaded_only
import tachiyomi.i18n.label_settings
import tachiyomi.i18n.label_stats
import tachiyomi.i18n.pref_category_about
import tachiyomi.i18n.pref_incognito_mode
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Translate
import tachiyomi.i18n.action_manage_duplicates
import tachiyomi.i18n.history
import tachiyomi.i18n.label_showcase
import tachiyomi.i18n.label_support_us
import tachiyomi.i18n.label_translation_queue
import tachiyomi.i18n.nox_sync_title

/**
 * Yōkai-inspired quick overflow card dialog invoked from top bars when using [AppLayoutStyle.YOKAI].
 */
@Composable
fun YokaiOverflowDialog(
    downloadedOnly: Boolean,
    onDownloadedOnlyChange: (Boolean) -> Unit,
    incognitoMode: Boolean,
    onIncognitoModeChange: (Boolean) -> Unit,
    onClickShowcase: (() -> Unit)? = null,
    onClickDuplicates: (() -> Unit)? = null,
    onClickHistory: (() -> Unit)? = null,
    onClickDownloadQueue: () -> Unit,
    onClickTranslationQueue: (() -> Unit)? = null,
    onClickCategories: () -> Unit,
    onClickStats: () -> Unit,
    onClickDataAndStorage: () -> Unit,
    onClickNoxSync: (() -> Unit)? = null,
    onClickSettings: () -> Unit,
    onClickSupportUs: () -> Unit = {},
    onClickAbout: () -> Unit,
    onDismissRequest: () -> Unit,
) {
    Dialog(onDismissRequest = onDismissRequest) {
        Surface(
            shape = RoundedCornerShape(24.dp),
            color = MaterialTheme.colorScheme.surfaceContainerHigh,
            tonalElevation = 8.dp,
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = 1.dp,
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f),
                    shape = RoundedCornerShape(24.dp),
                ),
        ) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(vertical = 12.dp),
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 20.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Image(
                        painter = painterResource(R.drawable.ic_nox_large),
                        contentDescription = null,
                        contentScale = ContentScale.Crop,
                        modifier = Modifier
                            .size(40.dp)
                            .clip(CircleShape)
                            .border(1.dp, MaterialTheme.colorScheme.tertiary.copy(alpha = 0.6f), CircleShape),
                    )
                    Spacer(modifier = Modifier.width(12.dp))
                    Column {
                        Text(
                            text = stringResource(MR.strings.app_name),
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                        )
                        Text(
                            text = "v${BuildConfig.VERSION_NAME}",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )

                OverflowSwitchRow(
                    icon = Icons.Outlined.CloudOff,
                    title = stringResource(MR.strings.label_downloaded_only),
                    checked = downloadedOnly,
                    onCheckedChange = onDownloadedOnlyChange,
                )
                OverflowSwitchRow(
                    icon = ImageVector.vectorResource(R.drawable.ic_glasses_24dp),
                    title = stringResource(MR.strings.pref_incognito_mode),
                    checked = incognitoMode,
                    onCheckedChange = onIncognitoModeChange,
                )

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )

                if (onClickShowcase != null) {
                    OverflowActionRow(
                        icon = Icons.Outlined.AccountCircle,
                        title = stringResource(MR.strings.label_showcase),
                        onClick = {
                            onDismissRequest()
                            onClickShowcase()
                        },
                    )
                }
                if (onClickDuplicates != null) {
                    OverflowActionRow(
                        icon = Icons.Outlined.ContentCopy,
                        title = stringResource(MR.strings.action_manage_duplicates),
                        onClick = {
                            onDismissRequest()
                            onClickDuplicates()
                        },
                    )
                }
                if (onClickHistory != null) {
                    OverflowActionRow(
                        icon = Icons.Outlined.History,
                        title = stringResource(MR.strings.history),
                        onClick = {
                            onDismissRequest()
                            onClickHistory()
                        },
                    )
                }
                OverflowActionRow(
                    icon = Icons.Outlined.GetApp,
                    title = stringResource(MR.strings.label_download_queue),
                    onClick = {
                        onDismissRequest()
                        onClickDownloadQueue()
                    },
                )
                if (onClickTranslationQueue != null) {
                    OverflowActionRow(
                        icon = Icons.Outlined.Translate,
                        title = stringResource(MR.strings.label_translation_queue),
                        onClick = {
                            onDismissRequest()
                            onClickTranslationQueue()
                        },
                    )
                }
                OverflowActionRow(
                    icon = Icons.AutoMirrored.Outlined.Label,
                    title = stringResource(MR.strings.categories),
                    onClick = {
                        onDismissRequest()
                        onClickCategories()
                    },
                )
                OverflowActionRow(
                    icon = Icons.Outlined.QueryStats,
                    title = stringResource(MR.strings.label_stats),
                    onClick = {
                        onDismissRequest()
                        onClickStats()
                    },
                )
                OverflowActionRow(
                    icon = Icons.Outlined.Storage,
                    title = stringResource(MR.strings.label_data_storage),
                    onClick = {
                        onDismissRequest()
                        onClickDataAndStorage()
                    },
                )
                if (onClickNoxSync != null) {
                    OverflowActionRow(
                        icon = Icons.Outlined.Sync,
                        title = stringResource(MR.strings.nox_sync_title),
                        onClick = {
                            onDismissRequest()
                            onClickNoxSync()
                        },
                    )
                }

                HorizontalDivider(
                    modifier = Modifier.padding(vertical = 6.dp),
                    color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.45f),
                )

                OverflowActionRow(
                    icon = Icons.Outlined.Settings,
                    title = stringResource(MR.strings.label_settings),
                    onClick = {
                        onDismissRequest()
                        onClickSettings()
                    },
                )
                OverflowActionRow(
                    icon = Icons.Outlined.VolunteerActivism,
                    title = stringResource(MR.strings.label_support_us),
                    onClick = {
                        onDismissRequest()
                        onClickSupportUs()
                    },
                )
                OverflowActionRow(
                    icon = Icons.Outlined.Info,
                    title = stringResource(MR.strings.pref_category_about),
                    onClick = {
                        onDismissRequest()
                        onClickAbout()
                    },
                )
                Spacer(modifier = Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun OverflowSwitchRow(
    icon: ImageVector,
    title: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.weight(1f),
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(22.dp),
            )
            Spacer(modifier = Modifier.width(14.dp))
            Text(
                text = title,
                style = MaterialTheme.typography.bodyLarge,
            )
        }
        Switch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            colors = noxSwitchColors(),
        )
    }
}

@Composable
private fun OverflowActionRow(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 20.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(22.dp),
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.bodyLarge,
        )
    }
}
