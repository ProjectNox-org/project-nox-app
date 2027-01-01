package eu.kanade.presentation.more.settings.widget

import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AddPhotoAlternate
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material3.DividerDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import eu.kanade.domain.ui.model.AppBackgroundCategory
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.theme.background.NoxAppBackground
import tachiyomi.i18n.MR
import tachiyomi.i18n.bg_section_animated
import tachiyomi.i18n.bg_section_custom
import tachiyomi.i18n.bg_section_png
import tachiyomi.i18n.pref_app_background
import tachiyomi.i18n.selected
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.secondaryItemAlpha
import java.io.File

@Composable
internal fun AppBackgroundPreferenceWidget(
    value: AppBackgroundStyle,
    customPngPath: String,
    customGifPath: String,
    onItemClick: (AppBackgroundStyle) -> Unit,
    onCustomPickRequest: (AppBackgroundStyle) -> Unit,
) {
    val animatedStyles = remember {
        AppBackgroundStyle.entries.filter { it.category == AppBackgroundCategory.ANIMATED }
    }
    val pngStyles = remember {
        AppBackgroundStyle.entries.filter { it.category == AppBackgroundCategory.STATIC_PNG }
    }
    val customStyles = remember {
        AppBackgroundStyle.entries.filter { it.category == AppBackgroundCategory.CUSTOM }
    }

    BasePreferenceWidget(
        title = stringResource(MR.strings.pref_app_background),
        subcomponent = {
            Column(
                modifier = Modifier.fillMaxWidth(),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                BackgroundSectionRow(
                    sectionTitle = stringResource(MR.strings.bg_section_animated),
                    styles = animatedStyles,
                    selectedStyle = value,
                    customPngPath = customPngPath,
                    customGifPath = customGifPath,
                    onCardClick = onItemClick,
                )

                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = PrefsHorizontalPadding),
                    color = DividerDefaults.color.copy(alpha = 0.55f),
                )

                BackgroundSectionRow(
                    sectionTitle = stringResource(MR.strings.bg_section_png),
                    styles = pngStyles,
                    selectedStyle = value,
                    customPngPath = customPngPath,
                    customGifPath = customGifPath,
                    onCardClick = onItemClick,
                )

                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = PrefsHorizontalPadding),
                    color = DividerDefaults.color.copy(alpha = 0.55f),
                )

                BackgroundSectionRow(
                    sectionTitle = stringResource(MR.strings.bg_section_custom),
                    styles = customStyles,
                    selectedStyle = value,
                    customPngPath = customPngPath,
                    customGifPath = customGifPath,
                    onCardClick = { clicked ->
                        val hasFile = when (clicked) {
                            AppBackgroundStyle.CUSTOM_PNG -> customPngPath.isNotBlank() && File(customPngPath).exists()
                            AppBackgroundStyle.CUSTOM_GIF -> customGifPath.isNotBlank() && File(customGifPath).exists()
                            else -> true
                        }
                        if (hasFile) {
                            onItemClick(clicked)
                        } else {
                            onCustomPickRequest(clicked)
                        }
                    },
                )
            }
        },
    )
}

@Composable
private fun BackgroundSectionRow(
    sectionTitle: String,
    styles: List<AppBackgroundStyle>,
    selectedStyle: AppBackgroundStyle,
    customPngPath: String,
    customGifPath: String,
    onCardClick: (AppBackgroundStyle) -> Unit,
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Text(
            text = sectionTitle,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = PrefsHorizontalPadding, vertical = 2.dp),
        )
        LazyRow(
            contentPadding = PaddingValues(horizontal = PrefsHorizontalPadding),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
        ) {
            items(
                items = styles,
                key = { it.name },
            ) { bgStyle ->
                val selected = selectedStyle == bgStyle
                val hasCustomAsset = when (bgStyle) {
                    AppBackgroundStyle.CUSTOM_PNG -> customPngPath.isNotBlank() && File(customPngPath).exists()
                    AppBackgroundStyle.CUSTOM_GIF -> customGifPath.isNotBlank() && File(customGifPath).exists()
                    else -> true
                }
                Column(
                    modifier = Modifier
                        .width(114.dp)
                        .padding(top = 4.dp, bottom = 4.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .aspectRatio(9f / 14f)
                            .border(
                                width = if (selected) 3.dp else 1.5.dp,
                                color = if (selected) MaterialTheme.colorScheme.primary else DividerDefaults.color,
                                shape = RoundedCornerShape(15.dp),
                            )
                            .padding(4.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .clickable { onCardClick(bgStyle) },
                    ) {
                        NoxAppBackground(
                            modifier = Modifier.fillMaxSize(),
                            styleOverride = bgStyle,
                            // Live-animate only the currently selected animated/GIF card so thumbnails stay light.
                            animationsOverride = if (selected && bgStyle.supportsAnimation) null else false,
                        ) {
                            if (!hasCustomAsset) {
                                Icon(
                                    imageVector = Icons.Filled.AddPhotoAlternate,
                                    contentDescription = stringResource(bgStyle.titleRes),
                                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                    modifier = Modifier
                                        .align(Alignment.Center)
                                        .size(28.dp),
                                )
                            }
                            if (selected) {
                                Icon(
                                    imageVector = Icons.Filled.CheckCircle,
                                    contentDescription = stringResource(MR.strings.selected),
                                    tint = MaterialTheme.colorScheme.tertiary,
                                    modifier = Modifier
                                        .align(Alignment.TopEnd)
                                        .padding(6.dp)
                                        .size(18.dp),
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Text(
                        text = stringResource(bgStyle.titleRes),
                        modifier = Modifier
                            .fillMaxWidth()
                            .secondaryItemAlpha(),
                        textAlign = TextAlign.Center,
                        maxLines = 2,
                        minLines = 2,
                        softWrap = true,
                        overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.bodySmall.copy(
                            lineBreak = LineBreak.Heading.copy(wordBreak = LineBreak.WordBreak.Phrase),
                        ),
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Normal,
                    )
                }
            }
        }
    }
}
