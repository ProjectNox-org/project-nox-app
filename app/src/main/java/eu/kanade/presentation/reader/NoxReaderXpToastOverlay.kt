package eu.kanade.presentation.reader

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import eu.kanade.domain.nox.NoxRewardFeedback
import eu.kanade.tachiyomi.R
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.i18n.xp_achievement_prefix
import tachiyomi.i18n.xp_achievement_unlocked
import tachiyomi.i18n.xp_chapter_completed
import tachiyomi.i18n.xp_level_progress
import tachiyomi.i18n.xp_leveled_up
import tachiyomi.i18n.xp_rank_suffix

@Composable
fun NoxReaderXpToastOverlay(
    reward: NoxRewardFeedback?,
    modifier: Modifier = Modifier,
) {
    AnimatedVisibility(
        visible = reward != null,
        enter = slideInVertically(initialOffsetY = { -it }) + fadeIn(),
        exit = slideOutVertically(targetOffsetY = { -it }) + fadeOut(),
        modifier = modifier
            .statusBarsPadding()
            .padding(top = 12.dp, start = 16.dp, end = 16.dp),
    ) {
        if (reward != null) {
            val purple = Color(0xFF2563EB)
            val gold = Color(0xFFFBBF24)
            Surface(
                shape = RoundedCornerShape(14.dp),
                shadowElevation = 8.dp,
                color = Color(0xFF09111F).copy(alpha = 0.94f),
                modifier = Modifier
                    .widthIn(max = 380.dp)
                    .border(
                        width = 1.dp,
                        brush = Brush.horizontalGradient(listOf(purple, gold, purple)),
                        shape = RoundedCornerShape(14.dp),
                    ),
            ) {
                Row(
                    modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    Image(
                        painter = painterResource(id = R.drawable.ic_project_schicksal),
                        contentDescription = null,
                        modifier = Modifier
                            .size(34.dp)
                            .clip(RoundedCornerShape(8.dp)),
                    )
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(3.dp),
                    ) {
                        val totalDisplayXp = reward.xpGained + reward.achievements.sumOf { it.xpReward }
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(6.dp),
                        ) {
                            Text(
                                text = if (reward.xpGained <= 0 && reward.achievements.isNotEmpty()) {
                                    stringResource(MR.strings.xp_achievement_unlocked)
                                } else {
                                    stringResource(MR.strings.xp_chapter_completed)
                                },
                                color = Color.White,
                                fontWeight = FontWeight.Bold,
                                fontSize = 13.sp,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                            if (totalDisplayXp > 0) {
                                Surface(
                                    color = gold.copy(alpha = 0.22f),
                                    shape = RoundedCornerShape(6.dp),
                                ) {
                                    Text(
                                        text = "+$totalDisplayXp XP",
                                        color = gold,
                                        fontWeight = FontWeight.ExtraBold,
                                        fontSize = 11.sp,
                                        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp),
                                    )
                                }
                            }
                        }

                        val rankSuffix = reward.rankPosition?.let { stringResource(MR.strings.xp_rank_suffix, it) }.orEmpty()
                        val lvlLine = if (reward.leveledUp) {
                            stringResource(MR.strings.xp_leveled_up, reward.level, rankSuffix)
                        } else {
                            stringResource(MR.strings.xp_level_progress, reward.level, reward.progressPercent, rankSuffix)
                        }
                        Text(
                            text = lvlLine,
                            color = if (reward.leveledUp) gold else Color(0xFFBFDBFE),
                            fontSize = 11.sp,
                            fontWeight = if (reward.leveledUp) FontWeight.Bold else FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )

                        if (reward.achievements.isNotEmpty()) {
                            Text(
                                text = stringResource(MR.strings.xp_achievement_prefix, reward.achievements.first().title),
                                color = Color(0xFFA7F3D0),
                                fontSize = 11.sp,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }

                        LinearProgressIndicator(
                            progress = { (reward.progressPercent.coerceIn(0, 100) / 100f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(4.dp)
                                .clip(RoundedCornerShape(4.dp))
                                .background(Color.White.copy(alpha = 0.12f)),
                            color = gold,
                            trackColor = Color.White.copy(alpha = 0.15f),
                        )
                    }
                }
            }
        }
    }
}
