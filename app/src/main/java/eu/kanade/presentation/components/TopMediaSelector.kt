package eu.kanade.presentation.components

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Brush
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Layers
import androidx.compose.material.icons.outlined.LiveTv
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Movie
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import dev.icerock.moko.resources.StringResource
import eu.kanade.domain.ui.model.AppLayoutStyle
import eu.kanade.presentation.layout.LocalAppLayoutStyle
import tachiyomi.i18n.MR
import tachiyomi.i18n.all
import tachiyomi.i18n.browse_media_anime
import tachiyomi.i18n.browse_media_manga
import tachiyomi.i18n.browse_media_novel
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.theme.active

/**
 * Manga / Anime / Light Novel selector integrated cleanly into the Library and Browse headers.
 * Adapts smoothly to the active [AppLayoutStyle], defaulting to Nox's sleek borderless tab strip
 * with a discrete animated underline indicator.
 */
@Composable
fun TopMediaSelector(
    selectedMedia: String,
    onSelectMedia: (String) -> Unit,
    modifier: Modifier = Modifier,
    showAll: Boolean = false,
    showMangas: Boolean = true,
    showAnimes: Boolean = true,
    showNovels: Boolean = true,
    showStreaming: Boolean = true,
) {
    val layoutStyle = LocalAppLayoutStyle.current
    val items = remember(showAll, showMangas, showAnimes, showNovels, showStreaming) {
        buildList {
            if (showAll) {
                add(MediaItem("All", MR.strings.all, Icons.Outlined.Layers))
            }
            if (showMangas) {
                add(MediaItem("Manga", MR.strings.browse_media_manga, Icons.Outlined.MenuBook))
            }
            if (showAnimes) {
                add(MediaItem("Anime", MR.strings.browse_media_anime, Icons.Outlined.Movie))
            }
            if (showNovels) {
                add(MediaItem("Novel", MR.strings.browse_media_novel, Icons.Outlined.AutoStories))
            }
            if (showStreaming) {
                add(MediaItem("Streaming", MR.strings.browse_media_anime, Icons.Outlined.LiveTv, labelText = "Streaming"))
            }
            if (isEmpty()) {
                add(MediaItem("Manga", MR.strings.browse_media_manga, Icons.Outlined.MenuBook))
            }
        }
    }

    when (layoutStyle) {
        AppLayoutStyle.TADAMI -> TadamiMediaPills(
            items = items,
            selectedMedia = selectedMedia,
            onSelectMedia = onSelectMedia,
            modifier = modifier,
        )
        AppLayoutStyle.YOKAI -> YokaiMediaStrip(
            items = items,
            selectedMedia = selectedMedia,
            onSelectMedia = onSelectMedia,
            modifier = modifier,
        )
        AppLayoutStyle.NOX,
        AppLayoutStyle.KOMIKKU,
        AppLayoutStyle.MIHON,
        -> NoxIntegratedMediaTabs(
            items = items,
            selectedMedia = selectedMedia,
            onSelectMedia = onSelectMedia,
            modifier = modifier,
        )
    }
}

@Composable
private fun NoxIntegratedMediaTabs(
    items: List<MediaItem>,
    selectedMedia: String,
    onSelectMedia: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val selectedIndex = items.indexOfFirst { it.key == selectedMedia }.coerceAtLeast(0)
    val glassEnabled = tachiyomi.presentation.core.components.material.LocalGlassEnabled.current
    val bgActive = eu.kanade.presentation.theme.background.LocalNoxBackgroundActive.current
    val fontScale = LocalDensity.current.fontScale
    val surfaceColor = MaterialTheme.colorScheme.surface

    Column(
        modifier = modifier
            .fillMaxWidth()
            .then(
                when {
                    glassEnabled -> Modifier.background(surfaceColor.copy(alpha = if (bgActive) 0.78f else 0.65f))
                    bgActive -> Modifier.background(surfaceColor.copy(alpha = 0.90f))
                    else -> Modifier
                },
            ),
    ) {
        BoxWithConstraints(
            modifier = Modifier.fillMaxWidth(),
        ) {
            val horizontalPadding = if (maxWidth < 380.dp) 6.dp else 12.dp
            val contentWidth = (maxWidth - horizontalPadding * 2).coerceAtLeast(0.dp)
            val useFlowWrap = fontScale >= 1.15f || (items.size >= 4 && contentWidth < 300.dp)
            if (useFlowWrap) {
                val listState = rememberLazyListState()
                LaunchedEffect(selectedIndex) {
                    if (selectedIndex in items.indices) {
                        listState.animateScrollToItem(selectedIndex)
                    }
                }
                LazyRow(
                    state = listState,
                    modifier = Modifier.fillMaxWidth(),
                    contentPadding = PaddingValues(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    itemsIndexed(items, key = { _, item -> item.key }) { _, item ->
                        val isSelected = item.key == selectedMedia
                        val tint by animateColorAsState(
                            targetValue = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            label = "mediaScrollTabTint",
                        )
                        val tabLabel = if (fontScale >= 1.2f && items.size >= 4 && maxWidth < 440.dp && item.key == "Novel") {
                            "Novels"
                        } else {
                            item.labelText ?: stringResource(item.label)
                        }
                        Box(
                            modifier = Modifier
                                .wrapContentWidth()
                                .defaultMinSize(minHeight = 44.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .semantics { selected = isSelected }
                                .clickable(role = Role.Tab, onClick = { onSelectMedia(item.key) })
                                .padding(horizontal = 6.dp),
                            contentAlignment = Alignment.Center,
                        ) {
                            Row(
                                modifier = Modifier.padding(bottom = 3.dp),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.Center,
                            ) {
                                Icon(
                                    imageVector = item.icon,
                                    contentDescription = null,
                                    tint = tint,
                                    modifier = Modifier.size(14.dp),
                                )
                                Spacer(modifier = Modifier.width(4.dp))
                                Text(
                                    text = tabLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = tint,
                                    maxLines = 1,
                                    softWrap = false,
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .width(36.dp)
                                    .height(3.dp)
                                    .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                                    .background(if (isSelected) MaterialTheme.colorScheme.active else Color.Transparent),
                            )
                        }
                    }
                }
                return@BoxWithConstraints
            }
            val isCompactWidth = contentWidth < 380.dp || items.size >= 4
            val narrowFiveTabs = items.size >= 5 && contentWidth < 430.dp
            val useProportionalWeights = items.size == 4 && contentWidth < 370.dp
            val weights = remember(items, useProportionalWeights) {
                if (useProportionalWeights) {
                    items.map { item ->
                        when (item.key) {
                            "Novel" -> 1.22f
                            "Streaming" -> 1.02f
                            "Manga" -> 0.88f
                            "Anime" -> 0.88f
                            else -> 1f
                        }
                    }
                } else {
                    List(items.size) { 1f }
                }
            }
            val totalWeight = remember(weights) { weights.sum() }
            val leadingWeightFraction = weights.take(selectedIndex).sum() / totalWeight
            val selectedWeightFraction = weights[selectedIndex] / totalWeight
            val indicatorOffset by animateDpAsState(
                targetValue = contentWidth * leadingWeightFraction,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "mediaIndicatorOffset",
            )
            val indicatorWidth by animateDpAsState(
                targetValue = contentWidth * selectedWeightFraction,
                animationSpec = spring(stiffness = Spring.StiffnessMediumLow),
                label = "mediaIndicatorWidth",
            )

            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = horizontalPadding),
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    items.forEachIndexed { index, item ->
                        val isSelected = item.key == selectedMedia
                        val tint by animateColorAsState(
                            targetValue = if (isSelected) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            label = "mediaTabTint",
                        )
                        Row(
                            modifier = Modifier
                                .weight(weights[index])
                                .defaultMinSize(minHeight = 38.dp)
                                .clip(RoundedCornerShape(10.dp))
                                .semantics { selected = isSelected }
                                .clickable(
                                    role = Role.Tab,
                                    interactionSource = remember { MutableInteractionSource() },
                                    indication = null,
                                    onClick = { onSelectMedia(item.key) },
                                )
                                .padding(horizontal = if (isCompactWidth) 2.dp else 6.dp),
                            horizontalArrangement = Arrangement.Center,
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Icon(
                                imageVector = item.icon,
                                contentDescription = null,
                                tint = tint,
                                modifier = Modifier.size(if (isCompactWidth) 13.dp else 16.dp),
                            )
                            Spacer(modifier = Modifier.width(if (isCompactWidth) 3.dp else 6.dp))
                            Text(
                                text = if (narrowFiveTabs && item.key == "Novel") {
                                    "Novels"
                                } else {
                                    item.labelText ?: stringResource(item.label)
                                },
                                style = if (items.size >= 4) {
                                    MaterialTheme.typography.labelSmall
                                } else if (isCompactWidth) {
                                    MaterialTheme.typography.labelMedium
                                } else {
                                    MaterialTheme.typography.labelLarge
                                },
                                fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                color = tint,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    }
                }

                // Sliding minimal pill underline indicator
                Box(
                    modifier = Modifier
                        .offset(x = indicatorOffset)
                        .width(indicatorWidth)
                        .padding(horizontal = 18.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(3.dp)
                            .clip(RoundedCornerShape(topStart = 3.dp, topEnd = 3.dp))
                            .background(MaterialTheme.colorScheme.active),
                    )
                }
            }
        }
        HorizontalDivider(
            color = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f),
        )
    }
}

@Composable
private fun TadamiMediaPills(
    items: List<MediaItem>,
    selectedMedia: String,
    onSelectMedia: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val glassEnabled = tachiyomi.presentation.core.components.material.LocalGlassEnabled.current
    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (glassEnabled) 0.62f else 0.85f),
        border = if (glassEnabled) {
            BorderStroke(1.dp, MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f))
        } else {
            null
        },
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(4.dp),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            items.forEach { item ->
                val isSelected = item.key == selectedMedia
                val containerColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.primaryContainer
                    } else {
                        Color.Transparent
                    },
                    label = "tadamiMediaPillBg",
                )
                val contentColor by animateColorAsState(
                    targetValue = if (isSelected) {
                        MaterialTheme.colorScheme.onPrimaryContainer
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                    label = "tadamiMediaPillFg",
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .defaultMinSize(minHeight = 34.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(containerColor)
                        .semantics { selected = isSelected }
                        .clickable(role = Role.Tab) { onSelectMedia(item.key) }
                        .padding(horizontal = 6.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = null,
                        tint = contentColor,
                        modifier = Modifier.size(15.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = item.labelText ?: stringResource(item.label),
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                        color = contentColor,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
private fun YokaiMediaStrip(
    items: List<MediaItem>,
    selectedMedia: String,
    onSelectMedia: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        items.forEach { item ->
            val isSelected = item.key == selectedMedia
            Surface(
                modifier = Modifier
                    .weight(1f)
                    .defaultMinSize(minHeight = 32.dp)
                    .semantics { selected = isSelected },
                shape = RoundedCornerShape(50),
                color = if (isSelected) {
                    MaterialTheme.colorScheme.primaryContainer
                } else {
                    MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = 0.7f)
                },
                onClick = { onSelectMedia(item.key) },
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 8.dp),
                    horizontalArrangement = Arrangement.Center,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = item.icon,
                        contentDescription = null,
                        tint = if (isSelected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        modifier = Modifier.size(14.dp),
                    )
                    Spacer(modifier = Modifier.width(5.dp))
                    Text(
                        text = item.labelText ?: stringResource(item.label),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (isSelected) {
                            MaterialTheme.colorScheme.onPrimaryContainer
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

private data class MediaItem(
    val key: String,
    val label: StringResource,
    val icon: ImageVector,
    val labelText: String? = null,
)
