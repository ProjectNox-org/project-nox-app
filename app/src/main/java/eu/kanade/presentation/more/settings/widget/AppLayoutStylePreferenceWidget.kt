package eu.kanade.presentation.more.settings.widget

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.domain.ui.model.AppLayoutStyle
import tachiyomi.i18n.MR
import tachiyomi.i18n.layout_style_default_badge
import tachiyomi.i18n.pref_layout_style
import tachiyomi.i18n.selected
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.secondaryItemAlpha

@Composable
internal fun AppLayoutStylePreferenceWidget(
    value: AppLayoutStyle,
    onItemClick: (AppLayoutStyle) -> Unit,
) {
    BasePreferenceWidget(
        title = stringResource(MR.strings.pref_layout_style),
        subcomponent = {
            Column {
                LazyRow(
                    contentPadding = PaddingValues(horizontal = PrefsHorizontalPadding),
                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                ) {
                    items(
                        items = AppLayoutStyle.entries,
                        key = { it.name },
                    ) { layoutStyle ->
                        val selected = value == layoutStyle
                        Column(
                            modifier = Modifier
                                .width(114.dp)
                                .padding(top = 8.dp)
                                .clip(RoundedCornerShape(14.dp))
                                .clickable(onClick = { onItemClick(layoutStyle) }),
                            horizontalAlignment = Alignment.CenterHorizontally,
                        ) {
                            LayoutStylePreviewCard(
                                style = layoutStyle,
                                selected = selected,
                            )
                            Spacer(modifier = Modifier.height(6.dp))
                            Text(
                                text = stringResource(layoutStyle.titleRes),
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .secondaryItemAlpha(),
                                textAlign = TextAlign.Center,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            if (layoutStyle.isDefault) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Surface(
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.tertiaryContainer,
                                ) {
                                    Text(
                                        text = stringResource(MR.strings.layout_style_default_badge),
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 1.dp),
                                        style = MaterialTheme.typography.labelSmall.copy(fontSize = 10.sp),
                                        color = MaterialTheme.colorScheme.onTertiaryContainer,
                                        maxLines = 1,
                                    )
                                }
                            } else {
                                Spacer(modifier = Modifier.height(17.dp))
                            }
                        }
                    }
                }
                Text(
                    text = stringResource(value.descriptionRes),
                    modifier = Modifier
                        .padding(horizontal = PrefsHorizontalPadding)
                        .padding(top = 4.dp, bottom = 8.dp)
                        .secondaryItemAlpha(),
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
    )
}

@Composable
private fun LayoutStylePreviewCard(
    style: AppLayoutStyle,
    selected: Boolean,
) {
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .aspectRatio(9f / 16f)
            .border(
                width = if (selected) 3.dp else 1.5.dp,
                color = if (selected) MaterialTheme.colorScheme.primary else DividerDefaults.color,
                shape = RoundedCornerShape(17.dp),
            )
            .padding(4.dp)
            .clip(RoundedCornerShape(13.dp))
            .background(MaterialTheme.colorScheme.background)
            .padding(6.dp),
    ) {
        // Top header preview differs per layout
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .height(22.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            when (style) {
                AppLayoutStyle.YOKAI -> {
                    // Pill search bar with overflow dot
                    Surface(
                        modifier = Modifier
                            .weight(1f)
                            .height(16.dp),
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxSize()
                                .padding(horizontal = 5.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Box(
                                modifier = Modifier
                                    .width(34.dp)
                                    .height(5.dp)
                                    .background(
                                        MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.5f),
                                        RoundedCornerShape(3.dp),
                                    ),
                            )
                            Box(
                                modifier = Modifier
                                    .size(7.dp)
                                    .background(MaterialTheme.colorScheme.tertiary, CircleShape),
                            )
                        }
                    }
                }
                else -> {
                    Box(
                        modifier = Modifier
                            .width(42.dp)
                            .height(8.dp)
                            .background(
                                MaterialTheme.colorScheme.onSurface.copy(alpha = 0.78f),
                                RoundedCornerShape(4.dp),
                            ),
                    )
                }
            }
            if (selected) {
                Icon(
                    imageVector = Icons.Filled.CheckCircle,
                    contentDescription = stringResource(MR.strings.selected),
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(14.dp),
                )
            }
        }

        // Media selector / category strip preview
        when (style) {
            AppLayoutStyle.NOX -> {
                // Sleek integrated underline media strip
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                ) {
                    repeat(3) { idx ->
                        Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Box(
                                modifier = Modifier
                                    .width(20.dp)
                                    .height(4.dp)
                                    .background(
                                        if (idx == 0) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                        },
                                        RoundedCornerShape(2.dp),
                                    ),
                            )
                            if (idx == 0) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Box(
                                    modifier = Modifier
                                        .width(16.dp)
                                        .height(2.dp)
                                        .background(MaterialTheme.colorScheme.tertiary, RoundedCornerShape(1.dp)),
                                )
                            }
                        }
                    }
                }
            }
            AppLayoutStyle.KOMIKKU -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    repeat(3) { idx ->
                        Column {
                            Box(
                                modifier = Modifier
                                    .width(20.dp)
                                    .height(4.dp)
                                    .background(
                                        if (idx == 0) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.35f)
                                        },
                                        RoundedCornerShape(2.dp),
                                    ),
                            )
                            if (idx == 0) {
                                Spacer(modifier = Modifier.height(2.dp))
                                Box(
                                    modifier = Modifier
                                        .width(20.dp)
                                        .height(2.dp)
                                        .background(MaterialTheme.colorScheme.primary),
                                )
                            }
                        }
                    }
                }
                HorizontalDivider(modifier = Modifier.padding(bottom = 4.dp))
            }
            AppLayoutStyle.TADAMI -> {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    repeat(3) { idx ->
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .height(10.dp)
                                .background(
                                    if (idx == 0) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.25f)
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainerHigh
                                    },
                                    RoundedCornerShape(5.dp),
                                ),
                        )
                    }
                }
            }
            AppLayoutStyle.YOKAI -> {
                // Grouped section header
                Box(
                    modifier = Modifier
                        .padding(vertical = 3.dp)
                        .width(34.dp)
                        .height(5.dp)
                        .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.7f), RoundedCornerShape(2.dp)),
                )
            }
            AppLayoutStyle.MIHON -> {
                // Classic chip tabs
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    repeat(3) { idx ->
                        Box(
                            modifier = Modifier
                                .width(22.dp)
                                .height(9.dp)
                                .background(
                                    if (idx ==
                                        0
                                    ) {
                                        MaterialTheme.colorScheme.primary
                                    } else {
                                        MaterialTheme.colorScheme.surfaceContainer
                                    },
                                    CircleShape,
                                ),
                        )
                    }
                }
            }
        }

        // Cover grid preview
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            repeat(2) {
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .fillMaxHeight(0.72f)
                        .background(
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                            RoundedCornerShape(if (style == AppLayoutStyle.TADAMI) 8.dp else 5.dp),
                        ),
                )
            }
        }

        // Bottom bar preview
        when (style) {
            AppLayoutStyle.NOX -> {
                // Floating pill bottom bar
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(18.dp),
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.surfaceVariant,
                    border = androidx.compose.foundation.BorderStroke(
                        0.8.dp,
                        MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                    ),
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        repeat(5) { idx ->
                            Box(
                                modifier = Modifier
                                    .size(if (idx == 0) 6.dp else 4.dp)
                                    .background(
                                        if (idx ==
                                            0
                                        ) {
                                            MaterialTheme.colorScheme.tertiary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                        },
                                        CircleShape,
                                    ),
                            )
                        }
                    }
                }
            }
            AppLayoutStyle.YOKAI -> {
                // Compact 3-tab docked bar
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                    shape = RoundedCornerShape(4.dp),
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        repeat(3) { idx ->
                            Box(
                                modifier = Modifier
                                    .width(if (idx == 0) 14.dp else 5.dp)
                                    .height(5.dp)
                                    .background(
                                        if (idx ==
                                            0
                                        ) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
                                        },
                                        CircleShape,
                                    ),
                            )
                        }
                    }
                }
            }
            AppLayoutStyle.TADAMI -> {
                // Translucent Aurora floating capsule
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(17.dp),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f),
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        repeat(4) { idx ->
                            Box(
                                modifier = Modifier
                                    .size(if (idx == 0) 6.dp else 4.dp)
                                    .background(
                                        if (idx ==
                                            0
                                        ) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.45f)
                                        },
                                        CircleShape,
                                    ),
                            )
                        }
                    }
                }
            }
            AppLayoutStyle.KOMIKKU, AppLayoutStyle.MIHON -> {
                // Classic docked bottom bar
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(16.dp),
                    color = MaterialTheme.colorScheme.surfaceContainer,
                ) {
                    Row(
                        modifier = Modifier.fillMaxSize(),
                        horizontalArrangement = Arrangement.SpaceEvenly,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        repeat(5) { idx ->
                            Box(
                                modifier = Modifier
                                    .width(if (idx == 0) 11.dp else 4.dp)
                                    .height(4.dp)
                                    .background(
                                        if (idx ==
                                            0
                                        ) {
                                            MaterialTheme.colorScheme.primary
                                        } else {
                                            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.4f)
                                        },
                                        CircleShape,
                                    ),
                            )
                        }
                    }
                }
            }
        }
    }
}
