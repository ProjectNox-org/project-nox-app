package eu.kanade.presentation.more.settings.screen

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.tachiyomi.data.telegram.TelegramCloudDestination
import eu.kanade.tachiyomi.data.telegram.TelegramWorkDestination
import tachiyomi.domain.telegram.TelegramPreferences
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.components.noxFilterChipColors
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState as prefCollectAsState
import tachiyomi.i18n.action_cancel
import tachiyomi.i18n.action_delete
import tachiyomi.i18n.action_save
import tachiyomi.i18n.tg_cloud_change_topic_title
import tachiyomi.i18n.tg_cloud_change_work_topic
import tachiyomi.i18n.tg_cloud_invalid_topic_link
import tachiyomi.i18n.tg_cloud_topic_fallback
import tachiyomi.i18n.tg_cloud_topic_id_or_link_label
import tachiyomi.i18n.tg_cloud_work_dests_empty
import tachiyomi.i18n.tg_cloud_work_dests_guide
import tachiyomi.i18n.tg_cloud_work_dests_title
import tachiyomi.i18n.tg_cloud_work_fallback

@Composable
internal fun TelegramWorkDestinationsCard(
    preferences: TelegramPreferences,
    modifier: Modifier = Modifier,
) {
    val workDestJson by preferences.cloudWorkDestinationsJson.prefCollectAsState()
    val topicsJson by preferences.cloudKnownTopicsJson.prefCollectAsState()
    val defaultChatId by preferences.chatId.prefCollectAsState()
    val defaultChatTitle by preferences.cloudChatTitle.prefCollectAsState()

    val destinations = remember(workDestJson) {
        TelegramCloudDestination.loadWorkDestinations(preferences)
    }
    val knownTopics = remember(topicsJson, defaultChatId) {
        if (defaultChatId.isNotBlank()) {
            TelegramCloudDestination.loadKnownTopicsForChat(preferences, defaultChatId)
        } else {
            TelegramCloudDestination.loadKnownTopics(preferences)
        }
    }
    var editing by remember { mutableStateOf<TelegramWorkDestination?>(null) }

    Surface(
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant),
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 6.dp),
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Forum,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(20.dp),
                )
                Text(
                    text = stringResource(MR.strings.tg_cloud_work_dests_title, destinations.size),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                )
            }
            Text(
                text = stringResource(MR.strings.tg_cloud_work_dests_guide),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (destinations.isEmpty()) {
                Text(
                    text = stringResource(MR.strings.tg_cloud_work_dests_empty),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            } else {
                destinations.forEach { dest ->
                    Surface(
                        onClick = { editing = dest },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 10.dp, vertical = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(end = 8.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Text(
                                    text = dest.mangaTitle.ifBlank {
                                        stringResource(MR.strings.tg_cloud_work_fallback, dest.mangaId)
                                    },
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = FontWeight.Medium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                                val topicDesc = dest.topicTitle?.takeIf { it.isNotBlank() }
                                    ?.let { "$it (#${dest.topicId ?: "-"})" }
                                    ?: stringResource(MR.strings.tg_cloud_topic_fallback, dest.topicId?.toString() ?: "-")
                                val targetChatRaw = dest.chatId.ifBlank { defaultChatId }
                                val chatDesc = defaultChatTitle.takeIf {
                                    it.isNotBlank() && (dest.chatId.isBlank() || dest.chatId == defaultChatId)
                                } ?: targetChatRaw
                                Text(
                                    text = "$topicDesc • $chatDesc",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.primary,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Row {
                                IconButton(onClick = { editing = dest }) {
                                    Icon(Icons.Outlined.Edit, contentDescription = stringResource(MR.strings.tg_cloud_change_work_topic))
                                }
                                IconButton(
                                    onClick = {
                                        TelegramCloudDestination.clearWorkDestination(
                                            preferences = preferences,
                                            mangaId = dest.mangaId,
                                            mangaTitle = dest.mangaTitle,
                                        )
                                    },
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.Delete,
                                        contentDescription = stringResource(MR.strings.action_delete),
                                        tint = MaterialTheme.colorScheme.error,
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    val targetEdit = editing
    if (targetEdit != null) {
        var topicField by remember(targetEdit) { mutableStateOf(targetEdit.topicId?.toString().orEmpty()) }
        var err by remember(targetEdit) { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = {
                Text(
                    targetEdit.mangaTitle.ifBlank { stringResource(MR.strings.tg_cloud_change_topic_title) },
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (knownTopics.isNotEmpty()) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            items(knownTopics.size) { i ->
                                val t = knownTopics[i]
                                FilterChip(
                                    selected = topicField.trim() == t.topicId.toString(),
                                    onClick = {
                                        err = null
                                        topicField = t.topicId.toString()
                                    },
                                    colors = noxFilterChipColors(),
                                    label = {
                                        Text(
                                            t.title.ifBlank { "#${t.topicId}" },
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    },
                                )
                            }
                        }
                    }
                    OutlinedTextField(
                        value = topicField,
                        onValueChange = { raw ->
                            err = null
                            val parsed = TelegramCloudDestination.parseTopicInput(raw)
                            topicField = if (parsed != null && raw.contains("t.me/", ignoreCase = true)) {
                                parsed.topicId.toString()
                            } else {
                                raw
                            }
                        },
                        label = { Text(stringResource(MR.strings.tg_cloud_topic_id_or_link_label)) },
                        isError = err != null,
                        supportingText = err?.let { msg -> { Text(msg) } },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            },
            dismissButton = {
                TextButton(onClick = { editing = null }) {
                    Text(stringResource(MR.strings.action_cancel))
                }
            },
            confirmButton = {
                val invalidMsg = stringResource(MR.strings.tg_cloud_invalid_topic_link)
                Button(
                    onClick = {
                        val trimmed = topicField.trim()
                        val tid = TelegramCloudDestination.parseTopicInput(trimmed)?.topicId
                        if (tid == null) {
                            err = invalidMsg
                            return@Button
                        }
                        val knownTitle = knownTopics.firstOrNull { it.topicId == tid }?.title
                        TelegramCloudDestination.upsertWorkDestination(
                            preferences = preferences,
                            destination = targetEdit.copy(
                                chatId = targetEdit.chatId.ifBlank { defaultChatId },
                                topicId = tid,
                                topicTitle = knownTitle,
                            ),
                        )
                        editing = null
                    },
                ) {
                    Text(stringResource(MR.strings.action_save))
                }
            },
        )
    }
}
