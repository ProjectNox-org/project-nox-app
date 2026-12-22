package eu.kanade.presentation.library.components

import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Folder
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.tooling.preview.PreviewLightDark
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.presentation.theme.TachiyomiPreviewTheme
import eu.kanade.tachiyomi.extension.ExtensionManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import tachiyomi.presentation.core.components.Badge
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

@Composable
internal fun DownloadsBadge(count: Int) {
    if (count > 0) {
        Badge(
            text = "$count",
            color = MaterialTheme.colorScheme.tertiary,
            textColor = MaterialTheme.colorScheme.onTertiary,
        )
    }
}

@Composable
internal fun UnreadBadge(count: Long) {
    if (count > 0) {
        Badge(text = "$count")
    }
}

private fun getFlagEmoji(language: String): String {
    return when (language.lowercase()) {
        "pt-br", "pt" -> "🇧🇷"
        "en" -> "🇺🇸"
        "es", "es-es" -> "🇪🇸"
        "es-la" -> "🇲🇽"
        "ja" -> "🇯🇵"
        "ko" -> "🇰🇷"
        "zh", "zh-hans", "zh-hant" -> "🇨🇳"
        "fr" -> "🇫🇷"
        "de" -> "🇩🇪"
        "it" -> "🇮🇹"
        "ru" -> "🇷🇺"
        "id" -> "🇮🇩"
        "vi" -> "🇻🇳"
        "th" -> "🇹🇭"
        "ar" -> "🇸🇦"
        "tr" -> "🇹🇷"
        "pl" -> "🇵🇱"
        "ro" -> "🇷🇴"
        else -> ""
    }
}

@Composable
internal fun LanguageBadge(
    isLocal: Boolean,
    sourceLanguage: String,
    sourceId: Long? = null,
) {
    if (isLocal) {
        Badge(
            imageVector = Icons.Outlined.Folder,
            color = MaterialTheme.colorScheme.tertiary,
            iconColor = MaterialTheme.colorScheme.onTertiary,
        )
    } else if (sourceLanguage.isNotEmpty()) {
        val extensionManager = remember { Injekt.get<ExtensionManager>() }
        val cachedIcon = remember(sourceId) {
            sourceId?.let { extensionManager.getCachedSourceIconBitmap(it) }
        }
        val iconBitmap = if (cachedIcon != null || sourceId == null) {
            cachedIcon
        } else {
            val extInitialized by extensionManager.isInitialized.collectAsState()
            val loadedIcon by produceState<ImageBitmap?>(
                initialValue = null,
                key1 = sourceId,
                key2 = extInitialized,
            ) {
                if (extInitialized) {
                    value = withContext(Dispatchers.IO) {
                        runCatching { extensionManager.getSourceIconBitmap(sourceId) }.getOrNull()
                    }
                }
            }
            loadedIcon
        }
        val flag = remember(sourceLanguage) { getFlagEmoji(sourceLanguage) }

        if (iconBitmap != null) {
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Image(
                    bitmap = iconBitmap,
                    contentDescription = null,
                    modifier = Modifier
                        .size(20.dp)
                        .clip(RoundedCornerShape(4.dp)),
                )
                if (flag.isNotEmpty()) {
                    Text(
                        text = flag,
                        fontSize = 13.sp,
                    )
                }
            }
        } else if (flag.isNotEmpty()) {
            Text(
                text = flag,
                fontSize = 13.sp,
            )
        }
    }
}

@PreviewLightDark
@Composable
private fun BadgePreview() {
    TachiyomiPreviewTheme {
        Column {
            DownloadsBadge(count = 10)
            UnreadBadge(count = 10)
            LanguageBadge(isLocal = true, sourceLanguage = "EN")
            LanguageBadge(isLocal = false, sourceLanguage = "EN")
        }
    }
}
