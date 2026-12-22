package eu.kanade.presentation.more.settings.screen.browse.components

import android.net.Uri
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.ContentCopy
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.tachiyomi.R
import mihon.domain.extension.model.ExtensionStore
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_copy_to_clipboard
import tachiyomi.i18n.action_delete
import tachiyomi.i18n.action_open_in_browser
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.icons.CustomIcons
import tachiyomi.presentation.core.icons.Discord

@Composable
fun ExtensionStoresContent(
    repos: List<ExtensionStore>,
    lazyListState: LazyListState,
    paddingValues: PaddingValues,
    onCopy: (ExtensionStore) -> Unit,
    onOpenWebsite: (ExtensionStore) -> Unit,
    onOpenDiscord: (ExtensionStore) -> Unit,
    onClickDelete: (ExtensionStore) -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyColumn(
        state = lazyListState,
        contentPadding = paddingValues,
        verticalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        modifier = modifier,
    ) {
        items(
            items = repos,
            key = { it.indexUrl },
        ) {
            ExtensionStoresListItem(
                modifier = Modifier.animateItem(),
                store = it,
                onOpenWebsite = { onOpenWebsite(it) },
                onOpenDiscord = { onOpenDiscord(it) },
                onCopy = { onCopy(it) },
                onDelete = { onClickDelete(it) },
            )
        }
    }
}

@Composable
private fun ExtensionStoresListItem(
    store: ExtensionStore,
    onOpenWebsite: () -> Unit,
    onOpenDiscord: () -> Unit,
    onCopy: () -> Unit,
    onDelete: () -> Unit,
    modifier: Modifier = Modifier,
) {
    ElevatedCard(
        modifier = modifier,
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(
                    start = MaterialTheme.padding.medium,
                    top = MaterialTheme.padding.medium,
                    end = MaterialTheme.padding.medium,
                ),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            ExtensionRepoIcon(
                name = store.name,
                indexUrl = store.indexUrl,
                iconSize = 28.dp,
            )
            Text(
                text = store.name,
                modifier = Modifier.padding(start = MaterialTheme.padding.medium),
                style = MaterialTheme.typography.titleMedium,
            )
            if (store.signingKey == "NOVEL_REPO" || store.badgeLabel.equals("Novel", ignoreCase = true)) {
                Text(
                    text = " [Novel]",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }

        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.End,
        ) {
            IconButton(onClick = onOpenWebsite) {
                Icon(
                    imageVector = Icons.Outlined.Public,
                    contentDescription = stringResource(MR.strings.action_open_in_browser),
                )
            }

            if (store.contact.discord != null) {
                IconButton(onClick = onOpenDiscord) {
                    Icon(
                        imageVector = CustomIcons.Discord,
                        contentDescription = null,
                    )
                }
            }

            IconButton(onClick = onCopy) {
                Icon(
                    imageVector = Icons.Outlined.ContentCopy,
                    contentDescription = stringResource(MR.strings.action_copy_to_clipboard),
                )
            }

            IconButton(onClick = onDelete) {
                Icon(
                    imageVector = Icons.Outlined.Delete,
                    contentDescription = stringResource(MR.strings.action_delete),
                )
            }
        }
    }
}

private val OFFICIAL_NOX_REPO_SLUGS = setOf(
    "manga-extensoes",
    "anime-extensoes",
    "novel-extensoes",
)

@Composable
internal fun ExtensionRepoIcon(
    name: String,
    indexUrl: String,
    iconSize: Dp = 28.dp,
    modifier: Modifier = Modifier,
) {
    val isOfficialNox = remember(indexUrl) { isOfficialNoxStoreUrl(indexUrl) }
    if (isOfficialNox) {
        Image(
            painter = painterResource(R.drawable.ic_nox_logo_transparent),
            contentDescription = null,
            modifier = modifier
                .size(iconSize)
                .clip(CircleShape),
        )
    } else {
        val letter = remember(name, indexUrl) {
            val clean = name.trim().ifEmpty {
                runCatching { Uri.parse(indexUrl).host.orEmpty() }.getOrDefault("")
            }
            clean.firstOrNull { it.isLetterOrDigit() }?.uppercaseChar()?.toString() ?: "R"
        }
        val bucket = remember(indexUrl) { kotlin.math.abs(indexUrl.hashCode()) % 3 }
        val containerColor = when (bucket) {
            0 -> MaterialTheme.colorScheme.primaryContainer
            1 -> MaterialTheme.colorScheme.secondaryContainer
            else -> MaterialTheme.colorScheme.tertiaryContainer
        }
        val contentColor = when (bucket) {
            0 -> MaterialTheme.colorScheme.onPrimaryContainer
            1 -> MaterialTheme.colorScheme.onSecondaryContainer
            else -> MaterialTheme.colorScheme.onTertiaryContainer
        }
        Box(
            modifier = modifier
                .size(iconSize)
                .clip(CircleShape)
                .background(containerColor),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                text = letter,
                color = contentColor,
                fontWeight = FontWeight.Bold,
                fontSize = (iconSize.value * 0.46f).sp,
                lineHeight = (iconSize.value * 0.50f).sp,
                maxLines = 1,
            )
        }
    }
}

internal fun isOfficialNoxStore(store: ExtensionStore): Boolean = isOfficialNoxStoreUrl(store.indexUrl)

internal fun isOfficialNoxStoreUrl(indexUrl: String): Boolean {
    val uri = runCatching { Uri.parse(indexUrl.trim()) }.getOrNull() ?: return false
    if (!uri.scheme.equals("https", ignoreCase = true)) return false
    val host = uri.host?.lowercase() ?: return false
    val segments = uri.pathSegments.orEmpty()
    return when (host) {
        "raw.githubusercontent.com", "github.com" -> {
            segments.size >= 2 &&
                segments[0].equals("ProjectNox-org", ignoreCase = true) &&
                segments[1].lowercase() in OFFICIAL_NOX_REPO_SLUGS
        }
        "cdn.jsdelivr.net" -> {
            segments.size >= 3 &&
                segments[0] == "gh" &&
                segments[1].equals("ProjectNox-org", ignoreCase = true) &&
                segments[2].substringBefore('@').lowercase() in OFFICIAL_NOX_REPO_SLUGS
        }
        else -> false
    }
}
