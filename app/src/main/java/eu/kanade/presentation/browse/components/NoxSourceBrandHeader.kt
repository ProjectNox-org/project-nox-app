package eu.kanade.presentation.browse.components

import android.content.Intent
import android.graphics.Bitmap
import android.graphics.Canvas
import androidx.compose.animation.animateContentSize
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.EmojiEvents
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import tachiyomi.core.common.i18n.stringResource as ctxStringResource
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.Login
import androidx.compose.material.icons.outlined.NoAdultContent
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.BiasAlignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.net.toUri
import coil3.compose.AsyncImage
import coil3.request.ImageRequest
import coil3.request.crossfade
import coil3.size.Size
import eu.kanade.domain.nox.NoxDirectLoginResult
import eu.kanade.domain.nox.NoxHistoryItemDto
import eu.kanade.domain.nox.NoxRankingResponseDto
import eu.kanade.domain.nox.NoxRecoverResult
import eu.kanade.domain.nox.NoxVaultSession
import eu.kanade.domain.nox.ProjectNoxConstants
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.launch
import java.text.NumberFormat
import java.util.Locale

private val NoxPurplePrimary = Color(0xFF8B5CF6)
private val NoxPurpleStrong = Color(0xFF7C3AED)
private val NoxPurpleSoft = Color(0xFFD8B4FE)
private val NoxGoldDark = Color(0xFFFBBF24)
private val NoxGoldLight = Color(0xFFB45309)

private fun noxCropAlignment(xPercent: Float, yPercent: Float): Alignment {
    val bx = ((xPercent.coerceIn(0f, 100f)) / 50f) - 1f
    val by = ((yPercent.coerceIn(0f, 100f)) / 50f) - 1f
    return BiasAlignment(bx, by)
}

@Composable
fun NoxSourceBrandHeader(
    session: NoxVaultSession?,
    adultEnabled: Boolean,
    adultMode: String,
    pendingSyncCount: Int,
    latestHistory: NoxHistoryItemDto?,
    onConnectClick: () -> Unit,
    onOpenProfileClick: () -> Unit,
    onOpenRankingClick: () -> Unit,
    onContinueLastReadClick: (NoxHistoryItemDto) -> Unit,
    onToggleAdultCatalog: () -> Unit,
    isExpanded: Boolean = false,
    onToggleExpanded: () -> Unit = {},
    modifier: Modifier = Modifier,
) {
    val context = LocalContext.current
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val numberFmt = remember { NumberFormat.getIntegerInstance(Locale.forLanguageTag("pt-BR")) }
    val progressTarget = if (session != null) (session.progressPercent.coerceIn(0, 100) / 100f) else 0f
    val animatedProgress by animateFloatAsState(
        targetValue = progressTarget,
        animationSpec = tween(durationMillis = 550),
        label = "nox_header_xp_progress",
    )

    val cardBase = MaterialTheme.colorScheme.surfaceContainerLow
    val overlayStart = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = if (isDark) 0.86f else 0.90f)
    val overlayMid = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDark) 0.74f else 0.82f)
    val overlayEnd = MaterialTheme.colorScheme.surfaceContainerLowest.copy(alpha = if (isDark) 0.88f else 0.92f)
    val titleColor = MaterialTheme.colorScheme.onSurface
    val subColor = MaterialTheme.colorScheme.onSurfaceVariant
    val goldColor = if (isDark) NoxGoldDark else NoxGoldLight
    val pillBg = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = if (isDark) 0.72f else 0.85f)
    val pillBorder = MaterialTheme.colorScheme.primary.copy(alpha = if (isDark) 0.34f else 0.28f)

    val bannerRequest = remember(session?.bannerUrl, context) {
        session?.bannerUrl?.takeIf { it.isNotBlank() }?.let { rawUrl ->
            ImageRequest.Builder(context)
                .data(rawUrl)
                .size(Size.ORIGINAL)
                .crossfade(true)
                .build()
        }
    }
    val avatarRequest = remember(session?.avatarUrl, context) {
        session?.avatarUrl?.takeIf { it.isNotBlank() }?.let { rawUrl ->
            ImageRequest.Builder(context)
                .data(rawUrl)
                .size(Size.ORIGINAL)
                .crossfade(true)
                .build()
        }
    }

    Surface(
        modifier = modifier
            .fillMaxWidth()
            .padding(
                horizontal = 12.dp,
                vertical = if (isExpanded) 6.dp else 1.dp,
            )
            .animateContentSize(animationSpec = tween(durationMillis = 200)),
        shape = RoundedCornerShape(if (isExpanded) 16.dp else 8.dp),
        tonalElevation = if (isExpanded) (if (isDark) 4.dp else 2.dp) else 0.dp,
        shadowElevation = if (isExpanded) 2.dp else 0.dp,
        color = if (isExpanded) {
            cardBase
        } else {
            MaterialTheme.colorScheme.surfaceContainerLow.copy(alpha = if (isDark) 0.80f else 0.96f)
        },
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .border(
                    width = if (isExpanded) 1.dp else 0.75.dp,
                    brush = if (isExpanded) {
                        Brush.horizontalGradient(
                            listOf(
                                NoxPurpleStrong.copy(alpha = if (isDark) 0.70f else 0.45f),
                                goldColor.copy(alpha = if (session != null) 0.55f else 0.25f),
                                NoxPurpleStrong.copy(alpha = if (isDark) 0.50f else 0.35f),
                            ),
                        )
                    } else {
                        Brush.horizontalGradient(
                            listOf(
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f),
                                MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.40f),
                            ),
                        )
                    },
                    shape = RoundedCornerShape(if (isExpanded) 16.dp else 8.dp),
                ),
        ) {
            if (isExpanded && session == null) {
                Image(
                    painter = painterResource(id = R.drawable.nox_bg_obsidian_nebula),
                    contentDescription = null,
                    contentScale = ContentScale.Crop,
                    modifier = Modifier.matchParentSize(),
                )
                Box(
                    modifier = Modifier
                        .matchParentSize()
                        .background(Brush.horizontalGradient(listOf(overlayStart, overlayMid, overlayEnd))),
                )
            } else if (isExpanded && session != null) {
                // Dedicated clean high-resolution banner showcase stage on top (92.dp), mirroring site profile banner
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(92.dp)
                        .align(Alignment.TopCenter)
                        .clipToBounds(),
                ) {
                    val bannerZoom = session.bannerCropZoom.coerceIn(1f, 3f)
                    val bannerAlign = remember(session.bannerCropX, session.bannerCropY) {
                        noxCropAlignment(session.bannerCropX, session.bannerCropY)
                    }
                    if (bannerRequest != null) {
                        AsyncImage(
                            model = bannerRequest,
                            contentDescription = session.bannerName.ifBlank { "Banner Project Nox" },
                            contentScale = ContentScale.Crop,
                            alignment = bannerAlign,
                            filterQuality = FilterQuality.High,
                            modifier = Modifier
                                .fillMaxSize()
                                .graphicsLayer {
                                    scaleX = bannerZoom
                                    scaleY = bannerZoom
                                    transformOrigin = TransformOrigin.Center
                                },
                        )
                    } else {
                        Image(
                            painter = painterResource(id = R.drawable.nox_bg_obsidian_nebula),
                            contentDescription = null,
                            contentScale = ContentScale.Crop,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }

                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(
                                Brush.verticalGradient(
                                    colorStops = arrayOf(
                                        0.0f to Color.Black.copy(alpha = 0.14f),
                                        0.45f to Color.Transparent,
                                        0.80f to cardBase.copy(alpha = 0.72f),
                                        1.0f to cardBase,
                                    ),
                                ),
                            ),
                    )

                    Surface(
                        onClick = onToggleExpanded,
                        color = Color.Black.copy(alpha = 0.50f),
                        shape = RoundedCornerShape(99.dp),
                        border = BorderStroke(1.dp, Color.White.copy(alpha = 0.22f)),
                        modifier = Modifier
                            .align(Alignment.TopEnd)
                            .padding(8.dp),
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(3.dp),
                            modifier = Modifier.padding(start = 8.dp, end = 6.dp, top = 3.dp, bottom = 3.dp),
                        ) {
                            Text(
                                text = "PROJECT NOX",
                                color = Color.White,
                                fontSize = 9.sp,
                                fontWeight = FontWeight.ExtraBold,
                                letterSpacing = 0.8.sp,
                            )
                            Icon(
                                imageVector = Icons.Outlined.KeyboardArrowUp,
                                contentDescription = "Recolher painel Project Nox",
                                tint = Color.White,
                                modifier = Modifier.size(13.dp),
                            )
                        }
                    }
                }
            }

            if (!isExpanded) {
                val frameColor = remember(session?.frameColor, isDark) {
                    val raw = session?.frameColor.orEmpty()
                    runCatching {
                        if (raw.startsWith("#")) {
                            Color(android.graphics.Color.parseColor(raw))
                        } else {
                            if (isDark) NoxPurplePrimary else NoxPurpleStrong
                        }
                    }.getOrDefault(if (isDark) NoxPurplePrimary else NoxPurpleStrong)
                }

                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable(onClick = onToggleExpanded)
                            .padding(horizontal = 8.dp, vertical = 3.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp),
                    ) {
                        if (session == null) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_nox_large),
                                contentDescription = "Project Nox",
                                modifier = Modifier
                                    .size(16.dp)
                                    .clip(RoundedCornerShape(4.dp)),
                            )
                            Text(
                                text = "Project Nox",
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                fontSize = 10.5.sp,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f),
                            )
                            Surface(
                                onClick = onConnectClick,
                                color = NoxPurpleStrong.copy(alpha = 0.85f),
                                shape = RoundedCornerShape(5.dp),
                            ) {
                                Text(
                                    text = "Entrar",
                                    color = Color.White,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    modifier = Modifier.padding(horizontal = 7.dp, vertical = 1.5.dp),
                                )
                            }
                        } else {
                            val avatarAlign = remember(session.avatarCropX, session.avatarCropY) {
                                noxCropAlignment(session.avatarCropX, session.avatarCropY)
                            }
                            val avatarZoom = session.avatarCropZoom.coerceIn(1f, 3f)
                            Box(
                                modifier = Modifier
                                    .size(18.dp)
                                    .clip(CircleShape)
                                    .background(if (isDark) Color(0xFF23153D) else Color(0xFFDDD6FE))
                                    .border(0.75.dp, frameColor.copy(alpha = 0.7f), CircleShape)
                                    .clipToBounds()
                                    .clickable(onClick = onOpenProfileClick),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (avatarRequest != null) {
                                    AsyncImage(
                                        model = avatarRequest,
                                        contentDescription = session.displayName,
                                        contentScale = ContentScale.Crop,
                                        alignment = avatarAlign,
                                        filterQuality = FilterQuality.High,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer {
                                                scaleX = avatarZoom
                                                scaleY = avatarZoom
                                                transformOrigin = TransformOrigin.Center
                                            },
                                    )
                                } else {
                                    Text(
                                        text = session.displayName.ifBlank { session.username }.take(1).uppercase(),
                                        color = titleColor,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 9.sp,
                                    )
                                }
                            }

                            Row(
                                modifier = Modifier.weight(1f),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                            ) {
                                val displayName = session.displayName.ifBlank { session.username }
                                val xpText = numberFmt.format(session.seasonXp.coerceAtLeast(session.xp))
                                Text(
                                    text = "$displayName · Nv.${session.level} · $xpText XP",
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    fontWeight = FontWeight.Medium,
                                    fontSize = 10.5.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f, fill = false),
                                )
                                if (session.rankPosition > 0) {
                                    Text(
                                        text = "#${session.rankPosition}",
                                        color = goldColor.copy(alpha = 0.85f),
                                        fontSize = 9.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        modifier = Modifier.clickable(onClick = onOpenRankingClick),
                                    )
                                }
                            }

                            val adultBg = if (adultEnabled) {
                                if (isDark) Color(0xFF5E1125).copy(alpha = 0.72f) else Color(0xFFFEE2E2)
                            } else {
                                Color.Transparent
                            }
                            val adultTxt = if (adultEnabled) {
                                if (isDark) Color(0xFFFFCDD2) else Color(0xFF9F1239)
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f)
                            }
                            val isAdultEligible = !session.ageStatus.equals("MINOR", ignoreCase = true)
                            Surface(
                                onClick = {
                                    if (!isAdultEligible) {
                                        context.toast(context.ctxStringResource(MR.strings.nox_adult_blocked_minor))
                                    } else {
                                        onToggleAdultCatalog()
                                    }
                                },
                                color = adultBg,
                                shape = RoundedCornerShape(4.dp),
                            ) {
                                Text(
                                    text = when {
                                        !adultEnabled || adultMode == "normal" -> "+18"
                                        adultMode == "adult" -> stringResource(MR.strings.nox_adult_only_chip)
                                        else -> stringResource(MR.strings.nox_adult_on_chip)
                                    },
                                    color = adultTxt,
                                    fontSize = 9.sp,
                                    fontWeight = FontWeight.Medium,
                                    modifier = Modifier.padding(horizontal = 4.dp, vertical = 1.dp),
                                )
                            }
                        }

                        Icon(
                            imageVector = Icons.Outlined.KeyboardArrowDown,
                            contentDescription = "Expandir painel Project Nox",
                            tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.8f),
                            modifier = Modifier.size(15.dp),
                        )
                    }

                    if (session != null) {
                        LinearProgressIndicator(
                            progress = { animatedProgress },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(1.5.dp),
                            color = goldColor.copy(alpha = 0.70f),
                            trackColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.25f),
                        )
                    }
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(
                            start = 12.dp,
                            end = 12.dp,
                            top = if (session == null) 10.dp else 58.dp,
                            bottom = 10.dp,
                        ),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                ) {
                    if (session == null) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                        ) {
                            Image(
                                painter = painterResource(id = R.drawable.ic_nox_large),
                                contentDescription = "Project Nox",
                                modifier = Modifier
                                    .size(42.dp)
                                    .clip(RoundedCornerShape(10.dp))
                                    .border(1.dp, NoxPurpleStrong.copy(alpha = 0.55f), RoundedCornerShape(10.dp)),
                            )
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = "PROJECT NOX OFICIAL",
                                    color = goldColor,
                                    fontSize = 11.sp,
                                    fontWeight = FontWeight.ExtraBold,
                                    letterSpacing = 0.8.sp,
                                )
                                Text(
                                    text = "Entre para sincronizar perfil, +18 e XP",
                                    color = subColor,
                                    fontSize = 12.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                            Button(
                                onClick = onConnectClick,
                                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 6.dp),
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = NoxPurpleStrong,
                                    contentColor = Color.White,
                                ),
                                shape = RoundedCornerShape(10.dp),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.Login,
                                    contentDescription = null,
                                    modifier = Modifier.size(16.dp),
                                )
                                Spacer(modifier = Modifier.width(6.dp))
                                Text(text = "Entrar", fontSize = 12.sp, fontWeight = FontWeight.SemiBold)
                            }
                            Surface(
                                onClick = onToggleExpanded,
                                color = pillBg,
                                shape = RoundedCornerShape(9.dp),
                                border = BorderStroke(1.dp, pillBorder),
                            ) {
                                Icon(
                                    imageVector = Icons.Outlined.KeyboardArrowUp,
                                    contentDescription = "Recolher painel Project Nox",
                                    tint = titleColor,
                                    modifier = Modifier
                                        .padding(5.dp)
                                        .size(18.dp),
                                )
                            }
                        }
                    } else {
                        val frameColor = remember(session.frameColor, isDark) {
                            runCatching {
                                if (session.frameColor.startsWith("#")) {
                                    Color(android.graphics.Color.parseColor(session.frameColor))
                                } else {
                                    if (isDark) NoxPurplePrimary else NoxPurpleStrong
                                }
                            }.getOrDefault(if (isDark) NoxPurplePrimary else NoxPurpleStrong)
                        }
                        val avatarAlign = remember(session.avatarCropX, session.avatarCropY) {
                            noxCropAlignment(session.avatarCropX, session.avatarCropY)
                        }
                        val avatarZoom = session.avatarCropZoom.coerceIn(1f, 3f)

                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable(onClick = onOpenProfileClick),
                            verticalAlignment = Alignment.Top,
                            horizontalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(60.dp)
                                    .clip(CircleShape)
                                    .background(cardBase)
                                    .padding(2.dp)
                                    .clip(CircleShape)
                                    .background(if (isDark) Color(0xFF23153D) else Color(0xFFDDD6FE))
                                    .border(2.dp, frameColor, CircleShape)
                                    .clipToBounds(),
                                contentAlignment = Alignment.Center,
                            ) {
                                if (avatarRequest != null) {
                                    AsyncImage(
                                        model = avatarRequest,
                                        contentDescription = session.displayName,
                                        contentScale = ContentScale.Crop,
                                        alignment = avatarAlign,
                                        filterQuality = FilterQuality.High,
                                        modifier = Modifier
                                            .fillMaxSize()
                                            .graphicsLayer {
                                                scaleX = avatarZoom
                                                scaleY = avatarZoom
                                                transformOrigin = TransformOrigin.Center
                                            },
                                    )
                                } else {
                                    Text(
                                        text = session.displayName.ifBlank { session.username }.take(1).uppercase(),
                                        color = titleColor,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 20.sp,
                                    )
                                }
                            }

                            Column(
                                modifier = Modifier
                                    .weight(1f)
                                    .padding(top = 34.dp),
                                verticalArrangement = Arrangement.spacedBy(2.dp),
                            ) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Text(
                                        text = session.displayName.ifBlank { session.username },
                                        color = titleColor,
                                        fontWeight = FontWeight.Bold,
                                        fontSize = 14.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f, fill = false),
                                    )
                                    if (session.equippedTitle.isNotBlank()) {
                                        Surface(
                                            color = if (isDark) {
                                                NoxPurpleStrong.copy(
                                                    alpha = 0.45f,
                                                )
                                            } else {
                                                Color(0xFF7C3AED).copy(alpha = 0.14f)
                                            },
                                            shape = RoundedCornerShape(6.dp),
                                        ) {
                                            Text(
                                                text = session.equippedTitle,
                                                color = if (isDark) NoxPurpleSoft else Color(0xFF5B21B6),
                                                fontSize = 10.sp,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                            )
                                        }
                                    }
                                }

                                val xpText = numberFmt.format(session.seasonXp.coerceAtLeast(session.xp))
                                Text(
                                    text = stringResource(
                                        MR.strings.nox_header_level_xp,
                                        session.level,
                                        xpText,
                                        session.progressPercent,
                                    ),
                                    color = subColor,
                                    fontSize = 11.sp,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )

                                LinearProgressIndicator(
                                    progress = { animatedProgress },
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .height(5.dp)
                                        .clip(RoundedCornerShape(4.dp)),
                                    color = goldColor,
                                    trackColor = if (isDark) {
                                        Color.White.copy(
                                            alpha = 0.16f,
                                        )
                                    } else {
                                        Color(0xFF6D28D9).copy(alpha = 0.16f)
                                    },
                                )
                            }

                            if (session.rankPosition > 0) {
                                Surface(
                                    onClick = onOpenRankingClick,
                                    color = goldColor.copy(alpha = if (isDark) 0.18f else 0.12f),
                                    shape = RoundedCornerShape(10.dp),
                                    border = BorderStroke(1.dp, goldColor.copy(alpha = 0.55f)),
                                    modifier = Modifier.padding(top = 34.dp),
                                ) {
                                    Column(
                                        horizontalAlignment = Alignment.CenterHorizontally,
                                        modifier = Modifier.padding(horizontal = 9.dp, vertical = 5.dp),
                                    ) {
                                        Text(
                                            text = "#${session.rankPosition}",
                                            color = goldColor,
                                            fontWeight = FontWeight.ExtraBold,
                                            fontSize = 13.sp,
                                        )
                                        Text(
                                            text = "RANK",
                                            color = if (isDark) Color(0xFFFDE68A) else goldColor,
                                            fontSize = 9.sp,
                                            fontWeight = FontWeight.Bold,
                                        )
                                    }
                                }
                            }
                        }

                        if (latestHistory != null) {
                            Surface(
                                onClick = { onContinueLastReadClick(latestHistory) },
                                shape = RoundedCornerShape(10.dp),
                                color = if (isDark) {
                                    NoxPurpleStrong.copy(
                                        alpha = 0.30f,
                                    )
                                } else {
                                    Color(0xFF7C3AED).copy(alpha = 0.12f)
                                },
                                border = BorderStroke(1.dp, NoxPurpleStrong.copy(alpha = 0.40f)),
                                modifier = Modifier.fillMaxWidth(),
                            ) {
                                Row(
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                                ) {
                                    Icon(
                                        imageVector = Icons.Outlined.PlayArrow,
                                        contentDescription = null,
                                        tint = goldColor,
                                        modifier = Modifier.size(16.dp),
                                    )
                                    val cleanChapter = latestHistory.chapterDisplayNumber.trim()
                                    val chapterTxt = when {
                                        cleanChapter.startsWith("Capítulo", ignoreCase = true) ||
                                            cleanChapter.startsWith("Chapter", ignoreCase = true) ||
                                            cleanChapter.equals("Prólogo", ignoreCase = true) ||
                                            cleanChapter.equals("Epílogo", ignoreCase = true) -> cleanChapter
                                        else -> stringResource(MR.strings.nox_header_chapter_num, cleanChapter)
                                    }
                                    val resumeTxt = stringResource(
                                        MR.strings.nox_header_continue,
                                        latestHistory.workTitle,
                                        chapterTxt,
                                    )
                                    Text(
                                        text = resumeTxt,
                                        color = titleColor,
                                        fontSize = 11.sp,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        modifier = Modifier.weight(1f),
                                    )
                                    if (pendingSyncCount > 0) {
                                        Icon(
                                            imageVector = Icons.Outlined.Sync,
                                            contentDescription = null,
                                            tint = goldColor,
                                            modifier = Modifier.size(13.dp),
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // Balanced equal-width quick actions so zero pills ever clip off the screen edge
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        if (session != null) {
                            NoxCompactHeaderPill(
                                text = stringResource(MR.strings.nox_header_profile),
                                icon = Icons.Outlined.AccountCircle,
                                iconTint = if (isDark) NoxPurpleSoft else NoxPurpleStrong,
                                textColor = titleColor,
                                bg = pillBg,
                                border = pillBorder,
                                onClick = onOpenProfileClick,
                                modifier = Modifier.weight(1f),
                            )
                        }

                        NoxCompactHeaderPill(
                            text = "Ranking",
                            icon = Icons.Outlined.EmojiEvents,
                            iconTint = goldColor,
                            textColor = if (isDark) Color(0xFFFDE68A) else Color(0xFF78350F),
                            bg = pillBg,
                            border = goldColor.copy(alpha = 0.35f),
                            onClick = onOpenRankingClick,
                            modifier = Modifier.weight(1f),
                        )

                        val isAdultEligible = session != null && !session.ageStatus.equals("MINOR", ignoreCase = true)
                        val adultLabel = when {
                            !adultEnabled || adultMode == "normal" -> stringResource(MR.strings.nox_header_adult_hidden)
                            adultMode == "adult" -> stringResource(MR.strings.nox_header_adult_only)
                            else -> stringResource(MR.strings.nox_header_adult_all)
                        }
                        val adultBg = if (adultEnabled && adultMode != "normal") {
                            if (isDark) Color(0xFF5E1125).copy(alpha = 0.90f) else Color(0xFFFEE2E2)
                        } else {
                            pillBg
                        }
                        val adultBorder = if (adultEnabled && adultMode != "normal") {
                            Color(0xFFE11D48).copy(alpha = 0.65f)
                        } else {
                            pillBorder
                        }
                        val adultTxt = if (adultEnabled && adultMode != "normal") {
                            if (isDark) Color(0xFFFFE4E6) else Color(0xFF9F1239)
                        } else {
                            subColor
                        }
                        NoxCompactHeaderPill(
                            text = adultLabel,
                            icon = if (isAdultEligible) {
                                Icons.Outlined.NoAdultContent
                            } else {
                                Icons.Outlined.Lock
                            },
                            iconTint = if (adultEnabled && adultMode != "normal") Color(0xFFE11D48) else subColor,
                            textColor = adultTxt,
                            bg = adultBg,
                            border = adultBorder,
                            onClick = {
                                if (session == null) {
                                    context.toast(context.ctxStringResource(MR.strings.nox_adult_sign_in_manage))
                                    onConnectClick()
                                } else if (!isAdultEligible) {
                                    context.toast(context.ctxStringResource(MR.strings.nox_adult_blocked_minor))
                                } else {
                                    onToggleAdultCatalog()
                                }
                            },
                            modifier = Modifier.weight(1.15f),
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun NoxCompactHeaderPill(
    text: String,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    iconTint: Color,
    textColor: Color,
    bg: Color,
    border: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.height(32.dp),
        shape = RoundedCornerShape(9.dp),
        color = bg,
        border = BorderStroke(1.dp, border),
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = iconTint,
                modifier = Modifier.size(14.dp),
            )
            Spacer(modifier = Modifier.width(4.dp))
            Text(
                text = text,
                color = textColor,
                fontSize = 11.sp,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
fun NoxDeviceAuthDialog(
    onDirectLogin: suspend (identifier: String, password: String, totpCode: String?) -> NoxDirectLoginResult,
    onRecoverPassword: suspend (identifier: String) -> NoxRecoverResult,
    onLoginSuccess: (String) -> Unit,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var identifier by remember { mutableStateOf("") }
    var password by remember { mutableStateOf("") }
    var totpCode by remember { mutableStateOf("") }
    var passwordVisible by remember { mutableStateOf(false) }
    var requiresTwoFactor by remember { mutableStateOf(false) }
    var isLoading by remember { mutableStateOf(false) }
    var errorMessage by remember { mutableStateOf<String?>(null) }
    var infoMessage by remember { mutableStateOf<String?>(null) }
    var showWebRecoverLink by remember { mutableStateOf(false) }

    val logoBitmap = remember {
        runCatching {
            val drawable = context.packageManager.getApplicationIcon(context.packageName)
            val width = drawable.intrinsicWidth.coerceIn(64, 192)
            val height = drawable.intrinsicHeight.coerceIn(64, 192)
            val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
            val canvas = Canvas(bmp)
            drawable.setBounds(0, 0, canvas.width, canvas.height)
            drawable.draw(canvas)
            bmp.asImageBitmap()
        }.getOrNull()
    }

    val enterIdError = stringResource(MR.strings.nox_auth_enter_identifier)
    val enterPassError = stringResource(MR.strings.nox_auth_enter_password)
    val enter2faError = stringResource(MR.strings.nox_auth_enter_2fa)
    val recoverEnterIdError = stringResource(MR.strings.nox_auth_recover_enter_id)

    fun submitLogin() {
        if (isLoading) return
        val cleanId = identifier.trim()
        if (cleanId.isEmpty()) {
            errorMessage = enterIdError
            infoMessage = null
            return
        }
        if (password.isEmpty()) {
            errorMessage = enterPassError
            infoMessage = null
            return
        }
        if (requiresTwoFactor && totpCode.isBlank()) {
            errorMessage = enter2faError
            infoMessage = null
            return
        }

        isLoading = true
        errorMessage = null
        infoMessage = null
        scope.launch {
            val result = onDirectLogin(cleanId, password, totpCode.trim().takeIf { it.isNotEmpty() })
            isLoading = false
            when (result) {
                is NoxDirectLoginResult.Success -> {
                    context.toast(context.getString(MR.strings.nox_auth_welcome.resourceId, result.displayName))
                    onLoginSuccess(result.displayName)
                }
                is NoxDirectLoginResult.RequiresTwoFactor -> {
                    requiresTwoFactor = true
                    errorMessage = result.message
                }
                is NoxDirectLoginResult.Error -> {
                    errorMessage = result.message
                }
            }
        }
    }

    AlertDialog(
        onDismissRequest = { if (!isLoading) onDismiss() },
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                if (logoBitmap != null) {
                    Image(
                        bitmap = logoBitmap,
                        contentDescription = "Project Nox",
                        modifier = Modifier
                            .size(40.dp)
                            .clip(RoundedCornerShape(10.dp)),
                    )
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "Project Nox",
                        fontWeight = FontWeight.Bold,
                        fontSize = 20.sp,
                        maxLines = 1,
                    )
                    Text(
                        text = stringResource(MR.strings.nox_auth_subtitle),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                    )
                }
            }
        },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                OutlinedTextField(
                    value = identifier,
                    onValueChange = {
                        identifier = it
                        errorMessage = null
                    },
                    label = { Text(stringResource(MR.strings.nox_auth_identifier_label)) },
                    singleLine = true,
                    enabled = !isLoading,
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Email,
                        imeAction = ImeAction.Next,
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                OutlinedTextField(
                    value = password,
                    onValueChange = {
                        password = it
                        errorMessage = null
                    },
                    label = { Text(stringResource(MR.strings.password)) },
                    singleLine = true,
                    enabled = !isLoading,
                    visualTransformation = if (passwordVisible) {
                        VisualTransformation.None
                    } else {
                        PasswordVisualTransformation()
                    },
                    trailingIcon = {
                        IconButton(onClick = { passwordVisible = !passwordVisible }) {
                            Icon(
                                imageVector = if (passwordVisible) {
                                    Icons.Outlined.VisibilityOff
                                } else {
                                    Icons.Outlined.Visibility
                                },
                                contentDescription = stringResource(
                                    if (passwordVisible) MR.strings.nox_auth_hide_password else MR.strings.nox_auth_show_password,
                                ),
                            )
                        }
                    },
                    keyboardOptions = KeyboardOptions(
                        keyboardType = KeyboardType.Password,
                        imeAction = if (requiresTwoFactor) ImeAction.Next else ImeAction.Done,
                    ),
                    keyboardActions = KeyboardActions(
                        onDone = { if (!requiresTwoFactor) submitLogin() },
                    ),
                    modifier = Modifier.fillMaxWidth(),
                )

                if (requiresTwoFactor) {
                    OutlinedTextField(
                        value = totpCode,
                        onValueChange = {
                            totpCode = it
                            errorMessage = null
                        },
                        label = { Text(stringResource(MR.strings.nox_auth_2fa_label)) },
                        singleLine = true,
                        enabled = !isLoading,
                        keyboardOptions = KeyboardOptions(imeAction = ImeAction.Done),
                        keyboardActions = KeyboardActions(onDone = { submitLogin() }),
                        modifier = Modifier.fillMaxWidth(),
                    )
                }

                if (!errorMessage.isNullOrBlank()) {
                    Text(
                        text = errorMessage!!,
                        color = MaterialTheme.colorScheme.error,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
                if (!infoMessage.isNullOrBlank()) {
                    Text(
                        text = infoMessage!!,
                        color = MaterialTheme.colorScheme.primary,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }

                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    TextButton(
                        enabled = !isLoading,
                        onClick = {
                            val clean = identifier.trim()
                            if (clean.isEmpty()) {
                                showWebRecoverLink = true
                                infoMessage = null
                                errorMessage = recoverEnterIdError
                                return@TextButton
                            }
                            isLoading = true
                            errorMessage = null
                            infoMessage = null
                            scope.launch {
                                val res = onRecoverPassword(clean)
                                isLoading = false
                                showWebRecoverLink = true
                                if (res.ok) {
                                    infoMessage = res.message
                                } else {
                                    errorMessage = res.message
                                }
                            }
                        },
                    ) {
                        Text(stringResource(MR.strings.nox_auth_forgot_password), fontSize = 12.sp)
                    }

                    if (showWebRecoverLink) {
                        TextButton(
                            enabled = !isLoading,
                            onClick = {
                                runCatching {
                                    context.startActivity(
                                        Intent(
                                            Intent.ACTION_VIEW,
                                            "${ProjectNoxConstants.OFFICIAL_SITE_URL}/recuperar".toUri(),
                                        ),
                                    )
                                }
                            },
                        ) {
                            Text(stringResource(MR.strings.nox_auth_open_site), fontSize = 12.sp)
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(
                onClick = { submitLogin() },
                enabled = !isLoading,
            ) {
                if (isLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                    )
                    Spacer(Modifier.width(8.dp))
                }
                Text(stringResource(MR.strings.nox_auth_sign_in))
            }
        },
        dismissButton = {
            TextButton(
                onClick = onDismiss,
                enabled = !isLoading,
            ) {
                Text(stringResource(MR.strings.action_cancel))
            }
        },
    )
}

@Composable
fun NoxSeasonRankingDialog(
    ranking: NoxRankingResponseDto?,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit,
) {
    val isDark = MaterialTheme.colorScheme.background.luminance() < 0.5f
    val goldColor = if (isDark) NoxGoldDark else NoxGoldLight
    val numberFmt = remember { NumberFormat.getIntegerInstance(Locale.forLanguageTag("pt-BR")) }
    LaunchedEffect(Unit) { onRefresh() }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                Icon(Icons.Outlined.EmojiEvents, contentDescription = null, tint = goldColor)
                Text(
                    text = ranking?.season?.name?.takeIf { it.isNotBlank() } ?: "Ranking Project Nox",
                    fontWeight = FontWeight.Bold,
                    fontSize = 16.sp,
                    lineHeight = 20.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        },
        text = {
            if (ranking == null) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(140.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    CircularProgressIndicator()
                }
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    ranking.me?.let { me ->
                        Surface(
                            color = MaterialTheme.colorScheme.primaryContainer,
                            shape = RoundedCornerShape(10.dp),
                            modifier = Modifier.fillMaxWidth(),
                        ) {
                            Text(
                                text = "Sua posição: #${me.rank} · Nível ${me.level} (${numberFmt.format(
                                    me.seasonXp,
                                )} XP)",
                                modifier = Modifier.padding(10.dp),
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.onPrimaryContainer,
                                fontSize = 12.sp,
                            )
                        }
                    }

                    LazyColumn(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(272.dp),
                        contentPadding = PaddingValues(vertical = 4.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        items(ranking.members.take(25), key = { it.id }) { member ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(8.dp),
                            ) {
                                Text(
                                    text = "#${member.rank}",
                                    fontWeight = FontWeight.Bold,
                                    color = if (member.rank <= 3) goldColor else MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.width(34.dp),
                                    fontSize = 13.sp,
                                )
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = member.displayName.ifBlank { member.username },
                                        fontWeight = FontWeight.Medium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                        fontSize = 13.sp,
                                    )
                                    Text(
                                        text = "Nv.${member.level} · ${member.title}",
                                        style = MaterialTheme.typography.bodySmall,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                                Text(
                                    text = "${numberFmt.format(member.seasonXp)} XP",
                                    fontWeight = FontWeight.SemiBold,
                                    fontSize = 12.sp,
                                )
                            }
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = onDismiss) {
                Text(stringResource(MR.strings.action_close))
            }
        },
    )
}
