package eu.kanade.presentation.manga.components

import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.sizeIn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.appendInlineContent
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Brush
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.HourglassEmpty
import androidx.compose.material.icons.filled.PersonOutline
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material.icons.outlined.AttachMoney
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Done
import androidx.compose.material.icons.outlined.DoneAll
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.Public
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.TrackChanges
import androidx.compose.material.icons.rounded.PublishedWithChanges
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ProvideTextStyle
import androidx.compose.material3.SuggestionChip
import androidx.compose.material3.SuggestionChipDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.runtime.LaunchedEffect
import androidx.core.graphics.ColorUtils
import coil3.SingletonImageLoader
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import eu.kanade.domain.ui.model.AppLayoutStyle
import eu.kanade.presentation.layout.LocalAppLayoutStyle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap
import androidx.compose.ui.text.LinkAnnotation
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withLink
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import com.mikepenz.markdown.model.markdownAnnotator
import com.mikepenz.markdown.model.markdownAnnotatorConfig
import com.mikepenz.markdown.utils.getUnescapedTextInNode
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.components.DropdownMenu
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.util.system.copyToClipboard
import kotlinx.datetime.TimeZone
import kotlinx.datetime.daysUntil
import org.intellij.markdown.MarkdownElementTypes
import org.intellij.markdown.MarkdownTokenTypes
import org.intellij.markdown.ast.findChildOfType
import tachiyomi.domain.manga.model.Manga
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_copy_to_clipboard
import tachiyomi.i18n.action_search
import tachiyomi.i18n.action_track
import tachiyomi.i18n.action_web_view
import tachiyomi.i18n.add_to_library
import tachiyomi.i18n.cancelled
import tachiyomi.i18n.completed
import tachiyomi.i18n.day
import tachiyomi.i18n.description_placeholder
import tachiyomi.i18n.in_library
import tachiyomi.i18n.licensed
import tachiyomi.i18n.manga_cover
import tachiyomi.i18n.manga_info_collapse
import tachiyomi.i18n.manga_info_expand
import tachiyomi.i18n.manga_interval_expected_update_soon
import tachiyomi.i18n.not_applicable
import tachiyomi.i18n.num_trackers
import tachiyomi.i18n.on_hiatus
import tachiyomi.i18n.ongoing
import tachiyomi.i18n.publishing_finished
import tachiyomi.i18n.unknown
import tachiyomi.i18n.unknown_author
import tachiyomi.i18n.unknown_title
import tachiyomi.presentation.core.components.material.DISABLED_ALPHA
import tachiyomi.presentation.core.components.material.Surface
import tachiyomi.presentation.core.components.material.TextButton
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.clickableNoIndication
import tachiyomi.presentation.core.util.collectAsState
import tachiyomi.presentation.core.util.secondaryItemAlpha
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import kotlin.math.roundToInt
import kotlin.time.Clock
import kotlin.time.Instant

private data class NoxAmbientPalette(
    val primary: Color,
    val secondary: Color,
)

private const val MAX_AMBIENT_PALETTE_CACHE = 64
private val coverAmbientPaletteCache: MutableMap<String, NoxAmbientPalette> =
    java.util.Collections.synchronizedMap(
        object : LinkedHashMap<String, NoxAmbientPalette>(MAX_AMBIENT_PALETTE_CACHE, 0.75f, true) {
            override fun removeEldestEntry(eldest: MutableMap.MutableEntry<String, NoxAmbientPalette>?): Boolean {
                return size > MAX_AMBIENT_PALETTE_CACHE
            }
        },
    )

private fun extractAmbientPaletteFromBitmap(bitmap: android.graphics.Bitmap): NoxAmbientPalette? {
    val w = bitmap.width
    val h = bitmap.height
    if (w <= 0 || h <= 0) return null
    val stepX = (w / 12).coerceAtLeast(1)
    val stepY = (h / 12).coerceAtLeast(1)
    var rSum = 0.0
    var gSum = 0.0
    var bSum = 0.0
    var weightSum = 0.0
    var rSec = 0.0
    var gSec = 0.0
    var bSec = 0.0
    var wSec = 0.0
    val hsv = FloatArray(3)
    var y = 0
    while (y < h) {
        var x = 0
        while (x < w) {
            val px = bitmap.getPixel(x, y)
            val a = android.graphics.Color.alpha(px)
            if (a > 128) {
                ColorUtils.colorToHSL(px, hsv)
                val sat = hsv[1]
                val lum = hsv[2]
                // Prefer mid-luminance vibrant tones; avoid pure black/white washing the glow.
                val lumWeight = if (lum in 0.14f..0.86f) 1.0 else 0.18
                val weight = (0.25 + sat * 1.65) * lumWeight
                val r = android.graphics.Color.red(px)
                val g = android.graphics.Color.green(px)
                val b = android.graphics.Color.blue(px)
                rSum += r * weight
                gSum += g * weight
                bSum += b * weight
                weightSum += weight
                // Lower-right region seeds the secondary ambient accent for a dual-tone stage.
                if (x >= w / 2 && y >= h / 3) {
                    rSec += r * weight
                    gSec += g * weight
                    bSec += b * weight
                    wSec += weight
                }
            }
            x += stepX
        }
        y += stepY
    }
    if (weightSum <= 0.0) return null
    val avgRgb = android.graphics.Color.rgb(
        (rSum / weightSum).roundToInt().coerceIn(0, 255),
        (gSum / weightSum).roundToInt().coerceIn(0, 255),
        (bSum / weightSum).roundToInt().coerceIn(0, 255),
    )
    ColorUtils.colorToHSL(avgRgb, hsv)
    hsv[1] = hsv[1].coerceIn(0.20f, 0.72f)
    hsv[2] = hsv[2].coerceIn(0.42f, 0.62f)
    val primaryColor = Color(ColorUtils.HSLToColor(hsv))

    val secColor = if (wSec > 0.0) {
        val secRgb = android.graphics.Color.rgb(
            (rSec / wSec).roundToInt().coerceIn(0, 255),
            (gSec / wSec).roundToInt().coerceIn(0, 255),
            (bSec / wSec).roundToInt().coerceIn(0, 255),
        )
        ColorUtils.colorToHSL(secRgb, hsv)
        hsv[1] = hsv[1].coerceIn(0.18f, 0.66f)
        hsv[2] = hsv[2].coerceIn(0.40f, 0.64f)
        Color(ColorUtils.HSLToColor(hsv))
    } else {
        ColorUtils.colorToHSL(primaryColor.toArgb(), hsv)
        hsv[0] = (hsv[0] + 42f) % 360f
        hsv[1] = hsv[1].coerceIn(0.22f, 0.62f)
        Color(ColorUtils.HSLToColor(hsv))
    }
    return NoxAmbientPalette(primary = primaryColor, secondary = secColor)
}

@Composable
fun MangaInfoBox(
    isTabletUi: Boolean,
    appBarPadding: Dp,
    manga: Manga,
    sourceName: String,
    isStubSource: Boolean,
    onCoverClick: () -> Unit,
    doSearch: (query: String, global: Boolean) -> Unit,
    modifier: Modifier = Modifier,
) {
    val uiPreferences = remember { Injekt.get<UiPreferences>() }
    val panoramaCover by uiPreferences.panoramaCover.collectAsState()
    val workDetailStyle by uiPreferences.workDetailStyle.collectAsState()
    val noxAmbientEnabled by uiPreferences.noxAmbientEnabled.collectAsState()
    val noxAmbientIntensity by uiPreferences.noxAmbientIntensity.collectAsState()
    val context = LocalContext.current
    val layoutStyle = LocalAppLayoutStyle.current
    val bgActive = LocalNoxBackgroundActive.current
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val fallbackPrimary = MaterialTheme.colorScheme.primary
    val fallbackSecondary = eu.kanade.presentation.theme.LocalNoxSecondaryAccent.current
    val cacheKey = "${manga.id}:${manga.coverLastModified}:${manga.thumbnailUrl.orEmpty()}"
    var ambientPalette by remember(cacheKey) {
        mutableStateOf(
            coverAmbientPaletteCache[cacheKey] ?: NoxAmbientPalette(fallbackPrimary, fallbackSecondary),
        )
    }

    LaunchedEffect(cacheKey, manga.thumbnailUrl, noxAmbientEnabled) {
        if (!noxAmbientEnabled) return@LaunchedEffect
        coverAmbientPaletteCache[cacheKey]?.let {
            ambientPalette = it
            return@LaunchedEffect
        }
        val extracted = withContext(Dispatchers.Default) {
            runCatching {
                val request = ImageRequest.Builder(context)
                    .data(manga)
                    .size(48, 72)
                    .allowHardware(false)
                    .build()
                val result = SingletonImageLoader.get(context).execute(request)
                if (result is SuccessResult) {
                    extractAmbientPaletteFromBitmap(result.image.toBitmap())
                } else {
                    null
                }
            }.getOrNull()
        }
        if (extracted != null) {
            coverAmbientPaletteCache[cacheKey] = extracted
            ambientPalette = extracted
        }
    }

    // R16 §09: Distinct 4-layout support with "nox" (Nox Original) default:
    // - "nox": borderless integrated dual-tone Nox Ambient stage + sharp 124dp lateral 2:3 cover
    // - "centered": cover centered ABOVE title with centered metadata & integrated action bar
    // - "cinematic": side-by-side hero WITH lush dual-tone Nox Ambient canopy gradient
    // - "compact": dense side-by-side hero without tall canopy overhead
    val useEditorialCentered = panoramaCover || workDetailStyle == "centered"
    val isCinematic = workDetailStyle == "cinematic"
    val isCompact = workDetailStyle == "compact"
    val isNoxOriginal = !useEditorialCentered && (workDetailStyle == "nox" || workDetailStyle.isBlank() || (!isCinematic && !isCompact))
    val intensityScale = when (noxAmbientIntensity) {
        "low" -> 0.55f
        "high" -> 1.25f
        else -> 1.0f
    }
    val glowAlphaPeak = (when {
        bgActive && isDark -> 0.22f
        isDark -> 0.20f
        else -> 0.14f
    }) * intensityScale

    // Dual-tone Nox Ambient stage without enlarged/blurred duplicate cover backdrop.
    Box(
        modifier = modifier
            .fillMaxWidth()
            .drawBehind {
                if (!noxAmbientEnabled) return@drawBehind
                if (isCinematic || isNoxOriginal) {
                    val canopyH = (if (isNoxOriginal) 220.dp else 200.dp).toPx().coerceAtMost(size.height)
                    val topFactor = if (isNoxOriginal) 1.05f else 1.15f
                    drawRect(
                        brush = Brush.verticalGradient(
                            0.0f to ambientPalette.primary.copy(alpha = (glowAlphaPeak * topFactor).coerceAtMost(0.34f)),
                            0.45f to androidx.compose.ui.graphics.lerp(ambientPalette.primary, ambientPalette.secondary, 0.45f).copy(alpha = (glowAlphaPeak * 0.50f).coerceAtMost(0.18f)),
                            1.0f to Color.Transparent,
                            startY = 0f,
                            endY = canopyH,
                        ),
                        size = Size(size.width, canopyH),
                    )
                }
                val cx1 = size.width * if (useEditorialCentered) 0.28f else 0.18f
                val cy1 = (appBarPadding.toPx() + size.height * if (isCinematic) 0.22f else 0.34f).coerceAtMost(size.height * 0.58f)
                val r1 = maxOf(size.width * 0.78f, size.height * 0.85f).coerceAtLeast(180f)
                drawRect(
                    brush = Brush.radialGradient(
                        0.0f to ambientPalette.primary.copy(alpha = glowAlphaPeak.coerceAtMost(0.32f)),
                        0.48f to ambientPalette.primary.copy(alpha = (glowAlphaPeak * 0.38f).coerceAtMost(0.16f)),
                        1.0f to Color.Transparent,
                        center = Offset(cx1, cy1),
                        radius = r1,
                    ),
                )
                val cx2 = size.width * 0.84f
                val cy2 = (appBarPadding.toPx() + size.height * if (isCinematic) 0.16f else 0.58f).coerceAtMost(size.height * 0.88f)
                val r2 = maxOf(size.width * 0.60f, size.height * 0.62f).coerceAtLeast(150f)
                drawRect(
                    brush = Brush.radialGradient(
                        0.0f to ambientPalette.secondary.copy(alpha = (glowAlphaPeak * 0.55f).coerceAtMost(0.20f)),
                        0.52f to ambientPalette.secondary.copy(alpha = (glowAlphaPeak * 0.18f).coerceAtMost(0.08f)),
                        1.0f to Color.Transparent,
                        center = Offset(cx2, cy2),
                        radius = r2,
                    ),
                )
            },
    ) {
        CompositionLocalProvider(LocalContentColor provides MaterialTheme.colorScheme.onSurface) {
            if (useEditorialCentered) {
                MangaAndSourceTitlesLarge(
                    appBarPadding = appBarPadding,
                    manga = manga,
                    sourceName = sourceName,
                    isStubSource = isStubSource,
                    isPanorama = panoramaCover,
                    layoutStyle = layoutStyle,
                    isTabletUi = isTabletUi,
                    isCinematic = isCinematic,
                    onCoverClick = onCoverClick,
                    onCoverLongClick = {
                        uiPreferences.panoramaCover.set(!panoramaCover)
                    },
                    doSearch = doSearch,
                )
            } else {
                MangaAndSourceTitlesSmall(
                    appBarPadding = appBarPadding,
                    manga = manga,
                    sourceName = sourceName,
                    isStubSource = isStubSource,
                    layoutStyle = layoutStyle,
                    isCinematic = isCinematic,
                    isCompact = isCompact,
                    isNoxOriginal = isNoxOriginal,
                    onCoverClick = onCoverClick,
                    onCoverLongClick = {
                        uiPreferences.panoramaCover.set(!panoramaCover)
                    },
                    doSearch = doSearch,
                )
            }
        }
    }
}

@Composable
fun MangaActionRow(
    favorite: Boolean,
    trackingCount: Int,
    nextUpdate: Instant?,
    isUserIntervalMode: Boolean,
    onAddToLibraryClicked: () -> Unit,
    onWebViewClicked: (() -> Unit)?,
    onWebViewLongClicked: (() -> Unit)?,
    onTrackingClicked: () -> Unit,
    onEditIntervalClicked: (() -> Unit)?,
    onEditCategory: (() -> Unit)?,
    modifier: Modifier = Modifier,
    showDisabledWebView: Boolean = false,
    webViewDisabledReason: String? = null,
    intervalLabelOverride: String? = null,
    addToLibraryLabelOverride: String? = null,
) {
    val defaultActionButtonColor = MaterialTheme.colorScheme.onSurface.copy(alpha = DISABLED_ALPHA)

    // Note: display days remaining for next update interval
    val nextUpdateDays = remember(nextUpdate) {
        return@remember if (nextUpdate != null) {
            val now = Clock.System.now()
            now.daysUntil(nextUpdate, TimeZone.currentSystemDefault()).coerceAtLeast(0)
        } else {
            null
        }
    }

    val isDarkDock = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    androidx.compose.material3.Surface(
        modifier = modifier
            .padding(horizontal = 12.dp, vertical = 6.dp)
            .fillMaxWidth(),
        shape = RoundedCornerShape(999.dp),
        color = if (isDarkDock) {
            MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.54f)
        } else {
            MaterialTheme.colorScheme.onSurface.copy(alpha = 0.05f)
        },
        border = BorderStroke(
            width = 1.dp,
            color = MaterialTheme.colorScheme.onSurface.copy(alpha = if (isDarkDock) 0.10f else 0.09f),
        ),
    ) {
        Row(
            modifier = Modifier
                .padding(4.dp)
                .height(IntrinsicSize.Max),
            horizontalArrangement = Arrangement.spacedBy(4.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
        MangaActionButton(
            title = if (favorite) {
                stringResource(MR.strings.in_library)
            } else {
                addToLibraryLabelOverride ?: stringResource(MR.strings.add_to_library)
            },
            icon = if (favorite) Icons.Filled.Favorite else Icons.Outlined.FavoriteBorder,
            color = if (favorite) MaterialTheme.colorScheme.primary else defaultActionButtonColor,
            onClick = onAddToLibraryClicked,
            onLongClick = onEditCategory,
            isActive = favorite,
            isLibraryAction = true,
        )
        MangaActionButton(
            title = intervalLabelOverride ?: when (nextUpdateDays) {
                null -> stringResource(MR.strings.not_applicable)
                0 -> stringResource(MR.strings.manga_interval_expected_update_soon)
                else -> pluralStringResource(
                    MR.plurals.day,
                    count = nextUpdateDays,
                    nextUpdateDays,
                )
            },
            icon = Icons.Default.HourglassEmpty,
            onClick = { onEditIntervalClicked?.invoke() },
            enabled = onEditIntervalClicked != null,
            isActive = isUserIntervalMode,
        )
        MangaActionButton(
            title = if (trackingCount == 0) {
                stringResource(MR.strings.action_track)
            } else {
                pluralStringResource(MR.plurals.num_trackers, count = trackingCount, trackingCount)
            },
            icon = if (trackingCount == 0) Icons.Outlined.TrackChanges else Icons.Rounded.PublishedWithChanges,
            color = if (trackingCount == 0) defaultActionButtonColor else MaterialTheme.colorScheme.primary,
            onClick = onTrackingClicked,
            isActive = trackingCount > 0,
            isTrackingAction = true,
        )
        if (onWebViewClicked != null) {
            MangaActionButton(
                title = stringResource(MR.strings.action_web_view),
                icon = Icons.Outlined.Public,
                color = defaultActionButtonColor,
                onClick = onWebViewClicked,
                onLongClick = onWebViewLongClicked,
                isActive = false,
            )
        } else if (showDisabledWebView) {
            MangaActionButton(
                title = stringResource(MR.strings.action_web_view),
                icon = Icons.Outlined.Public,
                color = defaultActionButtonColor,
                onClick = {},
                enabled = false,
                isActive = false,
                disabledReason = webViewDisabledReason,
            )
        }
        }
    }
}

@Composable
fun ExpandableMangaDescription(
    defaultExpandState: Boolean,
    description: String?,
    tagsProvider: () -> List<String>?,
    notes: String,
    onTagSearch: (String) -> Unit,
    onCopyTagToClipboard: (tag: String) -> Unit,
    onEditNotes: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier = modifier) {
        val (expanded, onExpanded) = rememberSaveable {
            mutableStateOf(defaultExpandState)
        }
        val desc =
            description.takeIf { !it.isNullOrBlank() } ?: stringResource(MR.strings.description_placeholder)

        MangaSummary(
            description = desc,
            expanded = expanded,
            notes = notes,
            onEditNotesClicked = onEditNotes,
            modifier = Modifier
                .padding(top = 8.dp)
                .padding(horizontal = 16.dp)
                .clickableNoIndication { onExpanded(!expanded) },
        )
        val tags = tagsProvider()
        if (!tags.isNullOrEmpty()) {
            Box(
                modifier = Modifier
                    .padding(top = 8.dp)
                    .padding(vertical = 12.dp)
                    .animateContentSize(animationSpec = spring())
                    .fillMaxWidth(),
            ) {
                val renderTagChip: @Composable (String) -> Unit = { tag ->
                    Box {
                        var showMenu by remember { mutableStateOf(false) }
                        TagsChip(
                            modifier = DefaultTagChipModifier,
                            text = tag,
                            onClick = { showMenu = true },
                        )
                        DropdownMenu(
                            expanded = showMenu,
                            onDismissRequest = { showMenu = false },
                        ) {
                            DropdownMenuItem(
                                text = { Text(text = stringResource(MR.strings.action_search)) },
                                onClick = {
                                    onTagSearch(tag)
                                    showMenu = false
                                },
                            )
                            DropdownMenuItem(
                                text = { Text(text = stringResource(MR.strings.action_copy_to_clipboard)) },
                                onClick = {
                                    onCopyTagToClipboard(tag)
                                    showMenu = false
                                },
                            )
                        }
                    }
                }
                if (expanded) {
                    FlowRow(
                        modifier = Modifier.padding(horizontal = 16.dp),
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                    ) {
                        tags.forEach { renderTagChip(it) }
                    }
                } else {
                    LazyRow(
                        contentPadding = PaddingValues(horizontal = MaterialTheme.padding.medium),
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
                    ) {
                        items(items = tags) { renderTagChip(it) }
                    }
                }
            }
        }
    }
}

@Composable
private fun MangaAndSourceTitlesLarge(
    appBarPadding: Dp,
    manga: Manga,
    sourceName: String,
    isStubSource: Boolean,
    isPanorama: Boolean = false,
    layoutStyle: AppLayoutStyle = AppLayoutStyle.NOX,
    isTabletUi: Boolean = false,
    isCinematic: Boolean = false,
    onCoverClick: () -> Unit,
    onCoverLongClick: (() -> Unit)? = null,
    doSearch: (query: String, global: Boolean) -> Unit,
) {
    val coverWidth = when {
        isPanorama -> null
        isTabletUi -> 164.dp
        isCinematic -> 160.dp
        layoutStyle == AppLayoutStyle.YOKAI -> 140.dp
        layoutStyle == AppLayoutStyle.KOMIKKU -> 136.dp
        else -> 142.dp
    }
    val coverShape = when {
        isPanorama -> RoundedCornerShape(16.dp)
        isCinematic -> RoundedCornerShape(16.dp)
        layoutStyle == AppLayoutStyle.YOKAI -> RoundedCornerShape(16.dp)
        else -> RoundedCornerShape(14.dp)
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(
                start = 20.dp,
                top = appBarPadding + if (isCinematic && !isPanorama && !isTabletUi) 22.dp else 10.dp,
                end = 20.dp,
                bottom = 6.dp,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        val coverType = if (isPanorama) MangaCover.Panorama else MangaCover.Book
        val coverModifier = (if (coverWidth != null) Modifier.width(coverWidth) else Modifier.fillMaxWidth(0.94f))
            .shadow(
                elevation = 14.dp,
                shape = coverShape,
                ambientColor = Color.Black.copy(alpha = 0.55f),
                spotColor = Color.Black.copy(alpha = 0.65f),
            )
            .clip(coverShape)
            .border(
                width = 0.75.dp,
                color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
                shape = coverShape,
            )
        coverType(
            modifier = coverModifier,
            data = manga,
            contentDescription = stringResource(MR.strings.manga_cover),
            shape = coverShape,
            onClick = onCoverClick,
            onLongClick = onCoverLongClick,
        )
        Spacer(modifier = Modifier.height(14.dp))
        MangaContentInfo(
            title = manga.title,
            author = manga.author,
            artist = manga.artist,
            status = manga.status,
            sourceName = sourceName,
            isStubSource = isStubSource,
            doSearch = doSearch,
            textAlign = TextAlign.Center,
            centered = true,
        )
    }
}

@Composable
private fun MangaAndSourceTitlesSmall(
    appBarPadding: Dp,
    manga: Manga,
    sourceName: String,
    isStubSource: Boolean,
    layoutStyle: AppLayoutStyle = AppLayoutStyle.MIHON,
    isCinematic: Boolean = false,
    isCompact: Boolean = false,
    isNoxOriginal: Boolean = false,
    onCoverClick: () -> Unit,
    onCoverLongClick: (() -> Unit)? = null,
    doSearch: (query: String, global: Boolean) -> Unit,
) {
    // R16 §09: Distinct Nox Original / cinematic / compact hero geometry matching Desktop WorkDetail.svelte 1:1
    val coverWidth = when {
        isCompact -> 84.dp
        isNoxOriginal -> 124.dp
        isCinematic -> 122.dp
        layoutStyle == AppLayoutStyle.TADAMI -> 118.dp
        else -> 110.dp
    }
    val topExtra = when {
        isCompact -> 6.dp
        isNoxOriginal -> 18.dp
        isCinematic -> 32.dp
        else -> 12.dp
    }
    val rowGap = if (isCompact) 12.dp else if (isNoxOriginal) 18.dp else 16.dp
    val coverShape = RoundedCornerShape(if (isCompact) 10.dp else if (isNoxOriginal) 14.dp else 12.dp)
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 16.dp, top = appBarPadding + topExtra, end = 16.dp, bottom = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(rowGap),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val context = LocalContext.current
        val coverRequest = remember(manga.id, manga.thumbnailUrl, manga.coverLastModified, context) {
            ImageRequest.Builder(context)
                .data(manga)
                .memoryCacheKey("${manga.thumbnailUrl};${manga.coverLastModified}#backdrop")
                .crossfade(true)
                .build()
        }
        MangaCover.Book(
            modifier = Modifier
                .widthIn(max = coverWidth)
                .shadow(
                    elevation = 10.dp,
                    shape = coverShape,
                    ambientColor = Color.Black.copy(alpha = 0.50f),
                    spotColor = Color.Black.copy(alpha = 0.60f),
                )
                .clip(coverShape)
                .border(
                    width = 0.75.dp,
                    color = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.14f),
                    shape = coverShape,
                )
                .align(Alignment.Top),
            data = coverRequest,
            contentDescription = stringResource(MR.strings.manga_cover),
            shape = coverShape,
            onClick = onCoverClick,
            onLongClick = onCoverLongClick,
        )
        Column(
            verticalArrangement = Arrangement.spacedBy(4.dp),
            modifier = Modifier.weight(1f),
        ) {
            MangaContentInfo(
                title = manga.title,
                author = manga.author,
                artist = manga.artist,
                status = manga.status,
                sourceName = sourceName,
                isStubSource = isStubSource,
                doSearch = doSearch,
                centered = false,
            )
        }
    }
}

@Composable
private fun ColumnScope.MangaContentInfo(
    title: String,
    author: String?,
    artist: String?,
    status: Long,
    sourceName: String,
    isStubSource: Boolean,
    doSearch: (query: String, global: Boolean) -> Unit,
    textAlign: TextAlign? = LocalTextStyle.current.textAlign,
    centered: Boolean = false,
) {
    val context = LocalContext.current
    Text(
        text = title.ifBlank { stringResource(MR.strings.unknown_title) },
        style = MaterialTheme.typography.titleLarge.copy(
            fontWeight = FontWeight.Bold,
            letterSpacing = (-0.2).sp,
        ),
        modifier = Modifier
            .then(if (centered) Modifier.fillMaxWidth() else Modifier)
            .clickableNoIndication(
                onLongClick = {
                    if (title.isNotBlank()) {
                        context.copyToClipboard(title, title)
                    }
                },
                onClick = { if (title.isNotBlank()) doSearch(title, true) },
            ),
        textAlign = textAlign,
        maxLines = 4,
        overflow = TextOverflow.Ellipsis,
    )

    Spacer(modifier = Modifier.height(if (centered) 4.dp else 2.dp))

    Row(
        modifier = Modifier
            .secondaryItemAlpha()
            .then(if (centered) Modifier.align(Alignment.CenterHorizontally) else Modifier),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.extraSmall),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Filled.PersonOutline,
            contentDescription = null,
            modifier = Modifier.size(15.dp),
        )
        Text(
            text = author?.takeIf { it.isNotBlank() } ?: stringResource(MR.strings.unknown_author),
            style = MaterialTheme.typography.titleSmall.copy(
                fontWeight = FontWeight.Medium,
                textDirection = androidx.compose.ui.text.style.TextDirection.Content,
            ),
            modifier = Modifier
                .weight(1f, fill = false)
                .clickableNoIndication(
                    onLongClick = {
                        if (!author.isNullOrBlank()) context.copyToClipboard(author, author)
                    },
                    onClick = { if (!author.isNullOrBlank()) doSearch(author, true) },
                ),
            textAlign = textAlign,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        if (!artist.isNullOrBlank() && artist != author) {
            Text(
                text = "•",
                style = MaterialTheme.typography.titleSmall,
                modifier = Modifier.padding(horizontal = 2.dp),
            )
            Icon(
                imageVector = Icons.Filled.Brush,
                contentDescription = null,
                modifier = Modifier.size(14.dp),
            )
            Text(
                text = artist,
                style = MaterialTheme.typography.titleSmall.copy(
                    fontWeight = FontWeight.Medium,
                    textDirection = androidx.compose.ui.text.style.TextDirection.Content,
                ),
                modifier = Modifier
                    .weight(1f, fill = false)
                    .clickableNoIndication(
                        onLongClick = { context.copyToClipboard(artist, artist) },
                        onClick = { doSearch(artist, true) },
                    ),
                textAlign = textAlign,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }

    Spacer(modifier = Modifier.height(6.dp))

    val statusText = when (status) {
        SManga.ONGOING.toLong() -> stringResource(MR.strings.ongoing)
        SManga.COMPLETED.toLong() -> stringResource(MR.strings.completed)
        SManga.LICENSED.toLong() -> stringResource(MR.strings.licensed)
        SManga.PUBLISHING_FINISHED.toLong() -> stringResource(MR.strings.publishing_finished)
        SManga.CANCELLED.toLong() -> stringResource(MR.strings.cancelled)
        SManga.ON_HIATUS.toLong() -> stringResource(MR.strings.on_hiatus)
        else -> stringResource(MR.strings.unknown)
    }
    val statusIcon = when (status) {
        SManga.ONGOING.toLong() -> Icons.Outlined.Schedule
        SManga.COMPLETED.toLong() -> Icons.Outlined.DoneAll
        SManga.LICENSED.toLong() -> Icons.Outlined.AttachMoney
        SManga.PUBLISHING_FINISHED.toLong() -> Icons.Outlined.Done
        SManga.CANCELLED.toLong() -> Icons.Outlined.Close
        SManga.ON_HIATUS.toLong() -> Icons.Outlined.Pause
        else -> Icons.Outlined.Block
    }
    val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val pillBg = if (isDark) {
        MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.52f)
    } else {
        MaterialTheme.colorScheme.surfaceContainerHighest.copy(alpha = 0.72f)
    }
    val pillBorder = MaterialTheme.colorScheme.outlineVariant.copy(alpha = if (isDark) 0.28f else 0.45f)

    FlowRow(
        modifier = if (centered) Modifier.align(Alignment.CenterHorizontally) else Modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp, if (centered) Alignment.CenterHorizontally else Alignment.Start),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        androidx.compose.material3.Surface(
            shape = RoundedCornerShape(999.dp),
            color = pillBg,
            border = BorderStroke(0.6.dp, pillBorder),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                Icon(
                    imageVector = statusIcon,
                    contentDescription = null,
                    modifier = Modifier.size(13.dp),
                    tint = if (status == SManga.ONGOING.toLong() && isDark) {
                        eu.kanade.presentation.theme.LocalNoxSecondaryAccent.current
                    } else {
                        MaterialTheme.colorScheme.onSurfaceVariant
                    },
                )
                Text(
                    text = statusText,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
        Surface(
            onClick = { doSearch(sourceName, false) },
            shape = RoundedCornerShape(999.dp),
            color = pillBg,
            border = BorderStroke(0.6.dp, pillBorder),
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 9.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                if (isStubSource) {
                    Icon(
                        imageVector = Icons.Filled.Warning,
                        contentDescription = null,
                        modifier = Modifier.size(13.dp),
                        tint = MaterialTheme.colorScheme.error,
                    )
                }
                Text(
                    text = sourceName,
                    style = MaterialTheme.typography.labelSmall.copy(fontWeight = FontWeight.Medium),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}

@Composable
private fun descriptionAnnotator(loadImages: Boolean, linkStyle: SpanStyle) = remember(loadImages, linkStyle) {
    markdownAnnotator(
        annotate = { content, child ->
            if (!loadImages && child.type == MarkdownElementTypes.IMAGE) {
                val inlineLink = child.findChildOfType(MarkdownElementTypes.INLINE_LINK)

                val url = inlineLink?.findChildOfType(MarkdownElementTypes.LINK_DESTINATION)
                    ?.getUnescapedTextInNode(content)
                    ?: inlineLink?.findChildOfType(MarkdownElementTypes.AUTOLINK)
                        ?.findChildOfType(MarkdownTokenTypes.AUTOLINK)
                        ?.getUnescapedTextInNode(content)
                    ?: return@markdownAnnotator false

                val textNode = inlineLink?.findChildOfType(MarkdownElementTypes.LINK_TITLE)
                    ?: inlineLink?.findChildOfType(MarkdownElementTypes.LINK_TEXT)
                val altText = textNode?.findChildOfType(MarkdownTokenTypes.TEXT)
                    ?.getUnescapedTextInNode(content).orEmpty()

                withLink(LinkAnnotation.Url(url = url)) {
                    pushStyle(linkStyle)
                    appendInlineContent(MARKDOWN_INLINE_IMAGE_TAG)
                    append(altText)
                    pop()
                }

                return@markdownAnnotator true
            }

            if (child.type in DISALLOWED_MARKDOWN_TYPES) {
                append(content.substring(child.startOffset, child.endOffset))
                return@markdownAnnotator true
            }

            false
        },
        config = markdownAnnotatorConfig(
            eolAsNewLine = true,
        ),
    )
}

@Composable
private fun MangaSummary(
    description: String,
    notes: String,
    expanded: Boolean,
    onEditNotesClicked: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val preferences = remember { Injekt.get<UiPreferences>() }
    val loadImages = remember { preferences.imagesInDescription.get() }
    val animProgress by animateFloatAsState(
        targetValue = if (expanded) 1f else 0f,
        label = "summary",
    )
    var needsExpand by remember(description, notes) { mutableStateOf(true) }
    val bgActive = LocalNoxBackgroundActive.current
    Layout(
        modifier = modifier.clipToBounds(),
        contents = listOf(
            {
                Text(
                    // Shows at least 3 lines if no notes
                    // when there are notes show 6
                    text = if (notes.isBlank()) "\n\n" else "\n\n\n\n\n",
                    style = MaterialTheme.typography.bodyMedium,
                )
            },
            {
                Column(
                    modifier = Modifier
                        .then(
                            if (bgActive) {
                                // True alpha fade on the last collapsed synopsis lines so no opaque
                                // black bar ever floats above the cosmic AMOLED purple background.
                                Modifier
                                    .graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
                                    .drawWithContent {
                                        drawContent()
                                        if (needsExpand && animProgress < 0.99f && size.height > 0f) {
                                            val fadeH = 34.dp.toPx().coerceAtMost(size.height)
                                            val brush = Brush.verticalGradient(
                                                colors = listOf(
                                                    Color.Black,
                                                    Color.Black.copy(alpha = animProgress),
                                                ),
                                                startY = size.height - fadeH,
                                                endY = size.height,
                                            )
                                            drawRect(
                                                brush = brush,
                                                topLeft = Offset(0f, size.height - fadeH),
                                                size = Size(size.width, fadeH),
                                                blendMode = BlendMode.DstIn,
                                            )
                                        }
                                    }
                            } else {
                                Modifier
                            },
                        ),
                ) {
                    MangaNotesSection(
                        content = notes,
                        expanded = expanded,
                        onEditNotes = onEditNotesClicked,
                    )
                    SelectionContainer {
                        MarkdownRender(
                            content = description,
                            modifier = Modifier.secondaryItemAlpha(),
                            annotator = descriptionAnnotator(
                                loadImages = loadImages,
                                linkStyle = getMarkdownLinkStyle().toSpanStyle(),
                            ),
                            loadImages = loadImages,
                        )
                    }
                }
            },
            {
                if (needsExpand) {
                    val image = AnimatedImageVector.animatedVectorResource(R.drawable.anim_caret_down)
                    if (bgActive) {
                        Box(contentAlignment = Alignment.Center) {
                            Icon(
                                painter = rememberAnimatedVectorPainter(image, !expanded),
                                contentDescription = stringResource(
                                    if (expanded) MR.strings.manga_info_collapse else MR.strings.manga_info_expand,
                                ),
                                tint = MaterialTheme.colorScheme.onBackground,
                            )
                        }
                    } else {
                        val colors = listOf(Color.Transparent, MaterialTheme.colorScheme.background)
                        Box(
                            modifier = Modifier.background(Brush.verticalGradient(colors = colors)),
                            contentAlignment = Alignment.Center,
                        ) {
                            Icon(
                                painter = rememberAnimatedVectorPainter(image, !expanded),
                                contentDescription = stringResource(
                                    if (expanded) MR.strings.manga_info_collapse else MR.strings.manga_info_expand,
                                ),
                                tint = MaterialTheme.colorScheme.onBackground,
                                modifier = Modifier.background(Brush.radialGradient(colors = colors.asReversed())),
                            )
                        }
                    }
                } else {
                    Box(Modifier)
                }
            },
        ),
    ) { (shrunk, actual, scrim), constraints ->
        val shrunkHeight = shrunk.single()
            .measure(constraints)
            .height
        val actualPlaceable = actual.single()
            .measure(constraints)
        val actualHeight = actualPlaceable.height
        val canExpand = actualHeight > shrunkHeight
        if (needsExpand != canExpand) {
            needsExpand = canExpand
        }
        val scrimHeight = if (canExpand) 24.dp.roundToPx() else 0
        val scrimPlaceable = scrim.single()
            .measure(Constraints.fixed(width = constraints.maxWidth, height = scrimHeight))

        val currentHeight = if (!canExpand) {
            actualHeight
        } else {
            val heightDelta = (actualHeight - shrunkHeight).coerceAtLeast(0)
            shrunkHeight + ((heightDelta + scrimHeight) * animProgress).roundToInt()
        }
        layout(constraints.maxWidth, currentHeight) {
            actualPlaceable.place(0, 0)
            if (canExpand) {
                scrimPlaceable.place(0, currentHeight - scrimHeight)
            }
        }
    }
}

private val DefaultTagChipModifier = Modifier.padding(vertical = 4.dp)

@Composable
private fun TagsChip(
    text: String,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val glassEnabled = tachiyomi.presentation.core.components.material.LocalGlassEnabled.current
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides 0.dp) {
        SuggestionChip(
            modifier = modifier,
            onClick = onClick,
            label = { Text(text = text, style = MaterialTheme.typography.bodySmall) },
            shape = MaterialTheme.shapes.small,
            colors = SuggestionChipDefaults.suggestionChipColors(
                containerColor = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = if (glassEnabled) 0.56f else 0.45f),
                labelColor = MaterialTheme.colorScheme.onSurfaceVariant,
            ),
            border = SuggestionChipDefaults.suggestionChipBorder(
                enabled = true,
                borderColor = if (glassEnabled) {
                    MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
                } else {
                    MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.35f)
                },
            ),
        )
    }
}

@Composable
private fun RowScope.MangaActionButton(
    title: String,
    icon: ImageVector,
    color: Color = Color.Unspecified,
    onClick: () -> Unit,
    onLongClick: (() -> Unit)? = null,
    enabled: Boolean = true,
    isActive: Boolean = false,
    isLibraryAction: Boolean = false,
    isTrackingAction: Boolean = false,
    disabledReason: String? = null,
) {
    val glassEnabled = tachiyomi.presentation.core.components.material.LocalGlassEnabled.current
    val isDarkSurface = MaterialTheme.colorScheme.surface.luminance() < 0.5f
    val primaryColor = MaterialTheme.colorScheme.primary
    val isDefaultNoxPurple = primaryColor == Color(0xFF9333EA)
    val secondaryAccent = eu.kanade.presentation.theme.LocalNoxSecondaryAccent.current
    val isHighlighted = (isLibraryAction && isActive) || (isTrackingAction && isActive)

    val rawHighlightBg = if (isDefaultNoxPurple) {
        Color(0xFF4C1D95)
    } else {
        lerp(Color(0xFF0A0612), primaryColor, if (isDarkSurface) 0.44f else 0.56f)
    }
    val highlightBg = if (eu.kanade.presentation.theme.contrastRatio(secondaryAccent, rawHighlightBg) < 3.0f) {
        lerp(Color(0xFF090610), primaryColor, 0.22f)
    } else {
        rawHighlightBg
    }
    val highlightContent = if (eu.kanade.presentation.theme.contrastRatio(secondaryAccent, highlightBg) >= 3.0f) {
        secondaryAccent
    } else {
        eu.kanade.presentation.theme.pickReadableForeground(highlightBg)
    }

    val containerColor = when {
        isHighlighted -> if (isDarkSurface) highlightBg.copy(alpha = if (glassEnabled) 0.82f else 0.88f) else highlightBg
        else -> MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (glassEnabled) 0.62f else 0.50f)
    }
    val contentColor = when {
        !enabled -> MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = DISABLED_ALPHA)
        isHighlighted -> highlightContent
        isActive -> MaterialTheme.colorScheme.onSurface
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    val borderColor = when {
        isHighlighted -> highlightContent.copy(alpha = 0.62f)
        glassEnabled -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.16f)
        else -> MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f)
    }
    val interactionSource = remember { androidx.compose.foundation.interaction.MutableInteractionSource() }
    val prevHighlighted = remember { mutableStateOf(isHighlighted) }
    val favPulse = remember { androidx.compose.animation.core.Animatable(1f) }
    LaunchedEffect(isHighlighted) {
        if (isHighlighted && !prevHighlighted.value) {
            favPulse.snapTo(1.16f)
            favPulse.animateTo(1f, androidx.compose.animation.core.tween(240))
        }
        prevHighlighted.value = isHighlighted
    }

    // ADENDO 02: organic pill action button with circular icon capsule inside the Nox Action Pill Dock.
    Surface(
        onClick = onClick,
        enabled = enabled,
        modifier = Modifier
            .weight(1f)
            .fillMaxHeight()
            .defaultMinSize(minHeight = 56.dp)
            .semantics {
                if (!enabled && !disabledReason.isNullOrBlank()) {
                    contentDescription = "$title — indisponível: $disabledReason"
                    stateDescription = disabledReason
                }
            }
            .then(if (enabled) Modifier.glassPress(interactionSource) else Modifier),
        onLongClick = if (enabled) onLongClick else null,
        interactionSource = interactionSource,
        shape = RoundedCornerShape(999.dp),
        color = if (isHighlighted) containerColor else Color.Transparent,
        border = if (isHighlighted) BorderStroke(1.dp, borderColor) else null,
    ) {
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(vertical = 6.dp, horizontal = 4.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.Center,
        ) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(androidx.compose.foundation.shape.CircleShape)
                    .background(
                        when {
                            isHighlighted -> highlightContent.copy(alpha = 0.18f)
                            else -> MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = icon,
                    contentDescription = null,
                    tint = contentColor,
                    modifier = Modifier
                        .size(16.dp)
                        .graphicsLayer {
                            val s = if (isHighlighted) favPulse.value else 1f
                            scaleX = s
                            scaleY = s
                        },
                )
            }
            Spacer(Modifier.height(3.dp))
            val fontScale = androidx.compose.ui.platform.LocalDensity.current.fontScale.coerceAtLeast(1f)
            val resolvedFontSize = (10.5f / fontScale.coerceAtMost(1.35f)).coerceAtLeast(8.0f).sp
            Text(
                text = title,
                color = contentColor,
                fontSize = resolvedFontSize,
                lineHeight = 12.sp,
                letterSpacing = (-0.15).sp,
                fontWeight = if (isHighlighted) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                textAlign = TextAlign.Center,
            )
        }
    }
}
