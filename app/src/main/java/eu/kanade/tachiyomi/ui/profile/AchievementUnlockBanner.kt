package eu.kanade.tachiyomi.ui.profile

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.EmojiEvents
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.compositeOver
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.domain.gamification.AchievementRarity
import eu.kanade.domain.gamification.NoxGamificationManager
import eu.kanade.domain.gamification.UnlockBannerEvent
import kotlinx.coroutines.delay
import tachiyomi.i18n.MR
import tachiyomi.i18n.ach_unlock_banner_group
import tachiyomi.i18n.ach_unlock_banner_normal
import tachiyomi.i18n.ach_unlock_banner_rare
import tachiyomi.presentation.core.i18n.stringResource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import tachiyomi.core.common.i18n.stringResource as ctxStringResource

@Composable
fun AchievementUnlockBannerHost(
    modifier: Modifier = Modifier,
) {
    val manager = remember { Injekt.get<NoxGamificationManager>() }
    val queue by manager.unlockQueue.collectAsState()
    val current = queue.firstOrNull()

    LaunchedEffect(current) {
        if (current != null) {
            delay(3_800L)
            manager.consumeUnlockBanner()
        }
    }

    Box(
        modifier = modifier
            .fillMaxWidth()
            .statusBarsPadding()
            .padding(horizontal = 14.dp, vertical = 10.dp),
        contentAlignment = Alignment.TopCenter,
    ) {
        AnimatedVisibility(
            visible = current != null,
            enter = slideInVertically { -it } + fadeIn(),
            exit = slideOutVertically { -it } + fadeOut(),
        ) {
            if (current != null) {
                AchievementUnlockBannerCard(
                    event = current,
                    onDismiss = { manager.consumeUnlockBanner() },
                )
            }
        }
    }
}

@Composable
private fun AchievementUnlockBannerCard(
    event: UnlockBannerEvent,
    onDismiss: () -> Unit,
) {
    val context = LocalContext.current
    val surfaceColor = MaterialTheme.colorScheme.surfaceContainerHigh
    val rarityColor = when (event) {
        is UnlockBannerEvent.Single -> Color(event.achievement.rarity.colorArgb)
        is UnlockBannerEvent.Group -> Color(
            event.achievements.maxByOrNull { it.rarity.ordinal }?.rarity?.colorArgb
                ?: AchievementRarity.RARE.colorArgb,
        )
    }
    val gradientColors = listOf(
        rarityColor.copy(alpha = 0.42f).compositeOver(surfaceColor),
        surfaceColor.copy(alpha = 0.96f),
    )

    Surface(
        modifier = Modifier
            .widthIn(max = 420.dp)
            .fillMaxWidth()
            .clickable { onDismiss() },
        shape = RoundedCornerShape(18.dp),
        border = BorderStroke(1.5.dp, rarityColor.copy(alpha = 0.75f)),
        shadowElevation = 10.dp,
    ) {
        Row(
            modifier = Modifier
                .background(Brush.horizontalGradient(gradientColors))
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            val iconName = when (event) {
                is UnlockBannerEvent.Single -> event.achievement.badgeIcon
                is UnlockBannerEvent.Group -> event.achievements.firstOrNull()?.badgeIcon
            }
            val resId = remember(iconName) {
                NoxGamificationManager.resolveBadgeDrawableRes(context, iconName)
            }
            Image(
                painter = painterResource(resId),
                contentDescription = null,
                modifier = Modifier
                    .size(44.dp)
                    .clip(RoundedCornerShape(10.dp)),
            )

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                val header = when (event) {
                    is UnlockBannerEvent.Single -> {
                        if (event.achievement.rarity.isCelebrated) {
                            stringResource(MR.strings.ach_unlock_banner_rare)
                        } else {
                            stringResource(MR.strings.ach_unlock_banner_normal)
                        }
                    }
                    is UnlockBannerEvent.Group -> stringResource(
                        MR.strings.ach_unlock_banner_group,
                        event.achievements.size,
                    )
                }
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    Icon(
                        imageVector = Icons.Default.EmojiEvents,
                        contentDescription = null,
                        tint = rarityColor,
                        modifier = Modifier.size(14.dp),
                    )
                    Text(
                        text = header,
                        fontSize = 10.sp,
                        letterSpacing = 1.sp,
                        fontWeight = FontWeight.Bold,
                        color = rarityColor,
                        maxLines = 1,
                    )
                }
                when (event) {
                    is UnlockBannerEvent.Single -> {
                        Text(
                            text = stringResource(event.achievement.titleRes),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = stringResource(event.achievement.descRes),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                    is UnlockBannerEvent.Group -> {
                        Text(
                            text = event.achievements.take(2).joinToString(" • ") {
                                context.ctxStringResource(it.titleRes)
                            },
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    }
                }
            }

            val xpText = when (event) {
                is UnlockBannerEvent.Single -> "+${event.achievement.xpReward} XP"
                is UnlockBannerEvent.Group -> "+${event.totalXp} XP"
            }
            if (xpText != "+0 XP") {
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = rarityColor.copy(alpha = 0.22f),
                ) {
                    Text(
                        text = xpText,
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = rarityColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            }
        }
    }
}
