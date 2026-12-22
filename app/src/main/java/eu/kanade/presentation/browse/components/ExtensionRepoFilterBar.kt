package eu.kanade.presentation.browse.components

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.presentation.more.settings.screen.browse.components.ExtensionRepoIcon
import mihon.domain.extension.model.RepoFilterOption
import mihon.domain.extension.model.shortenRepoLabel
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.ext_group_by_repo
import tachiyomi.i18n.at.ext_repo_all
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource

@Composable
fun ExtensionRepoFilterBar(
    repos: List<RepoFilterOption>,
    selectedRepoUrl: String?,
    groupByRepo: Boolean,
    onSelectRepo: (String?) -> Unit,
    onToggleGroupByRepo: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (repos.isEmpty()) return

    LazyRow(
        modifier = modifier.fillMaxWidth(),
        contentPadding = PaddingValues(
            horizontal = MaterialTheme.padding.medium,
            vertical = 4.dp,
        ),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        item(key = "repo-all") {
            FilterChip(
                selected = selectedRepoUrl == null,
                onClick = { onSelectRepo(null) },
                label = {
                    Text(
                        text = stringResource(ATMR.strings.ext_repo_all),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = if (selectedRepoUrl == null) {
                    {
                        Icon(
                            imageVector = Icons.Outlined.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    }
                } else {
                    null
                },
            )
        }

        if (repos.size > 1) {
            item(key = "repo-group-toggle") {
                FilterChip(
                    selected = groupByRepo,
                    onClick = onToggleGroupByRepo,
                    label = {
                        Text(
                            text = stringResource(ATMR.strings.ext_group_by_repo),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    leadingIcon = {
                        Icon(
                            imageVector = Icons.Outlined.FolderCopy,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    },
                )
            }
        }

        items(
            items = repos,
            key = { repo -> "repo-${repo.indexUrl}" },
        ) { repo ->
            val isSelected = selectedRepoUrl == repo.indexUrl
            FilterChip(
                selected = isSelected,
                onClick = { onSelectRepo(if (isSelected) null else repo.indexUrl) },
                label = {
                    Text(
                        text = repo.displayName,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                },
                leadingIcon = {
                    if (isSelected) {
                        Icon(
                            imageVector = Icons.Outlined.Check,
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                        )
                    } else {
                        ExtensionRepoIcon(
                            name = repo.displayName,
                            indexUrl = repo.indexUrl,
                            iconSize = 18.dp,
                        )
                    }
                },
            )
        }
    }
}

internal fun formatRepoOriginLabel(
    originRepoName: String?,
    updateRepoName: String? = null,
): String? {
    val base = originRepoName?.takeIf { it.isNotBlank() }
    val target = updateRepoName?.takeIf { it.isNotBlank() }
    return when {
        base != null && target != null && !base.equals(target, ignoreCase = false) -> "$base → $target"
        base != null -> base
        target != null -> target
        else -> null
    }
}

internal fun formatCompactRepoOriginLabel(
    originRepoName: String?,
    updateRepoName: String? = null,
): String? {
    val base = originRepoName?.takeIf { it.isNotBlank() }?.let(::shortenRepoLabel)
    val target = updateRepoName?.takeIf { it.isNotBlank() }?.let(::shortenRepoLabel)
    return when {
        base != null && target != null && !base.equals(target, ignoreCase = false) -> "@$base → @$target"
        base != null -> "@$base"
        target != null -> "@$target"
        else -> null
    }
}
