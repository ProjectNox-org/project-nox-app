package eu.kanade.presentation.more.settings.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.defaultMinSize
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.HelpOutline
import androidx.compose.material.icons.outlined.AutoFixHigh
import androidx.compose.material.icons.outlined.CloudSync
import androidx.compose.material.icons.outlined.ExpandLess
import androidx.compose.material.icons.outlined.ExpandMore
import androidx.compose.material.icons.outlined.Forum
import androidx.compose.material.icons.outlined.Shield
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import tachiyomi.i18n.MR
import tachiyomi.presentation.core.i18n.stringResource
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.presentation.util.Screen
import tachiyomi.i18n.nox_tut_dc_faq1_a
import tachiyomi.i18n.nox_tut_dc_faq1_q
import tachiyomi.i18n.nox_tut_dc_header
import tachiyomi.i18n.nox_tut_dc_hero_subtitle
import tachiyomi.i18n.nox_tut_dc_hero_title
import tachiyomi.i18n.nox_tut_dc_step1_body
import tachiyomi.i18n.nox_tut_dc_step1_title
import tachiyomi.i18n.nox_tut_dc_step2_body
import tachiyomi.i18n.nox_tut_dc_step2_title
import tachiyomi.i18n.nox_tut_dc_step3_body
import tachiyomi.i18n.nox_tut_dc_step3_title
import tachiyomi.i18n.nox_tut_dc_tip_body
import tachiyomi.i18n.nox_tut_dc_tip_title
import tachiyomi.i18n.nox_tut_faq_header
import tachiyomi.i18n.nox_tut_step_by_step
import tachiyomi.i18n.nox_tut_tgc_faq1_a
import tachiyomi.i18n.nox_tut_tgc_faq1_q
import tachiyomi.i18n.nox_tut_tgc_faq2_a
import tachiyomi.i18n.nox_tut_tgc_faq2_q
import tachiyomi.i18n.nox_tut_tgc_header
import tachiyomi.i18n.nox_tut_tgc_hero_subtitle
import tachiyomi.i18n.nox_tut_tgc_hero_title
import tachiyomi.i18n.nox_tut_tgc_step1_body
import tachiyomi.i18n.nox_tut_tgc_step1_title
import tachiyomi.i18n.nox_tut_tgc_step2_body
import tachiyomi.i18n.nox_tut_tgc_step2_title
import tachiyomi.i18n.nox_tut_tgc_step3_body
import tachiyomi.i18n.nox_tut_tgc_step3_title
import tachiyomi.i18n.nox_tut_tgc_tip_body
import tachiyomi.i18n.nox_tut_tgc_tip_title
import tachiyomi.i18n.nox_tut_tge_faq1_a
import tachiyomi.i18n.nox_tut_tge_faq1_q
import tachiyomi.i18n.nox_tut_tge_header
import tachiyomi.i18n.nox_tut_tge_hero_subtitle
import tachiyomi.i18n.nox_tut_tge_hero_title
import tachiyomi.i18n.nox_tut_tge_step1_body
import tachiyomi.i18n.nox_tut_tge_step1_title
import tachiyomi.i18n.nox_tut_tge_step2_body
import tachiyomi.i18n.nox_tut_tge_step2_title
import tachiyomi.i18n.nox_tut_tge_step3_body
import tachiyomi.i18n.nox_tut_tge_step3_title
import tachiyomi.i18n.nox_tut_tge_tip_body
import tachiyomi.i18n.nox_tut_tge_tip_title
import tachiyomi.i18n.nox_tut_tr_faq1_a
import tachiyomi.i18n.nox_tut_tr_faq1_q
import tachiyomi.i18n.nox_tut_tr_faq2_a
import tachiyomi.i18n.nox_tut_tr_faq2_q
import tachiyomi.i18n.nox_tut_tr_header
import tachiyomi.i18n.nox_tut_tr_hero_subtitle
import tachiyomi.i18n.nox_tut_tr_hero_title
import tachiyomi.i18n.nox_tut_tr_step1_body
import tachiyomi.i18n.nox_tut_tr_step1_title
import tachiyomi.i18n.nox_tut_tr_step2_body
import tachiyomi.i18n.nox_tut_tr_step2_title
import tachiyomi.i18n.nox_tut_tr_step3_body
import tachiyomi.i18n.nox_tut_tr_step3_title
import tachiyomi.i18n.nox_tut_tr_step4_body
import tachiyomi.i18n.nox_tut_tr_step4_title
import tachiyomi.i18n.nox_tut_tr_tip_body
import tachiyomi.i18n.nox_tut_tr_tip_title
import tachiyomi.i18n.nox_tutorial_guided_action

enum class NoxExclusiveTutorialTopic {
    TRANSLATION,
    TELEGRAM_CLOUD,
    TELEGRAM_EXTENSION,
    DISCORD,
}

private data class TutorialStepSpec(
    val title: String,
    val body: String,
)

private data class TutorialFaqSpec(
    val question: String,
    val answer: String,
)

private data class ExclusiveTutorialSpec(
    val headerTitle: String,
    val heroTitle: String,
    val heroSubtitle: String,
    val tipTitle: String,
    val tipBody: String,
    val icon: ImageVector,
    val steps: List<TutorialStepSpec>,
    val faqs: List<TutorialFaqSpec>,
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun NoxExclusiveHeroCard(
    icon: ImageVector,
    title: String,
    subtitle: String,
    badgeText: String,
    badgeActive: Boolean,
    primaryActionLabel: String? = null,
    onPrimaryAction: (() -> Unit)? = null,
    secondaryActionLabel: String? = null,
    onSecondaryAction: (() -> Unit)? = null,
    tutorialActionLabel: String? = null,
    onOpenTutorial: () -> Unit,
) {
    val accent = if (badgeActive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.secondary
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 8.dp),
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        border = BorderStroke(1.dp, accent.copy(alpha = 0.42f)),
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .background(
                    Brush.linearGradient(
                        colors = listOf(
                            accent.copy(alpha = 0.14f),
                            MaterialTheme.colorScheme.surfaceContainerHigh,
                        ),
                    ),
                )
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Box(
                    modifier = Modifier
                        .size(44.dp)
                        .clip(RoundedCornerShape(12.dp))
                        .background(accent.copy(alpha = 0.16f)),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = icon,
                        contentDescription = null,
                        tint = accent,
                        modifier = Modifier.size(24.dp),
                    )
                }
                Column(
                    modifier = Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                    )
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = accent.copy(alpha = 0.18f),
                ) {
                    Text(
                        text = badgeText,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.SemiBold,
                        color = accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
                    )
                }
            }

            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                if (primaryActionLabel != null && onPrimaryAction != null) {
                    Button(
                        onClick = onPrimaryAction,
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    ) {
                        Text(primaryActionLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (secondaryActionLabel != null && onSecondaryAction != null) {
                    OutlinedButton(
                        onClick = onSecondaryAction,
                        modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                    ) {
                        Text(secondaryActionLabel, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                OutlinedButton(
                    onClick = onOpenTutorial,
                    modifier = Modifier.defaultMinSize(minHeight = 44.dp),
                ) {
                    Icon(
                        imageVector = Icons.AutoMirrored.Outlined.HelpOutline,
                        contentDescription = null,
                        modifier = Modifier.size(16.dp),
                    )
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        tutorialActionLabel ?: stringResource(MR.strings.nox_tutorial_guided_action),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

class NoxExclusiveTutorialScreen(
    private val topic: NoxExclusiveTutorialTopic,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val spec = tutorialSpecFor(topic)

        Scaffold(
            topBar = {
                TopAppBar(
                    title = {
                        Text(
                            text = spec.headerTitle,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                    },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                        }
                    },
                )
            },
        ) { paddingValues ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(paddingValues)
                    .navigationBarsPadding()
                    .imePadding(),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                item(key = "hero") {
                    Surface(
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(48.dp)
                                    .clip(RoundedCornerShape(14.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.16f)),
                                contentAlignment = Alignment.Center,
                            ) {
                                Icon(
                                    imageVector = spec.icon,
                                    contentDescription = null,
                                    tint = MaterialTheme.colorScheme.primary,
                                    modifier = Modifier.size(26.dp),
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = spec.heroTitle,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.Bold,
                                )
                                Text(
                                    text = spec.heroSubtitle,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                item(key = "steps_header") {
                    Text(
                        text = stringResource(MR.strings.nox_tut_step_by_step),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }

                itemsIndexed(spec.steps, key = { idx, _ -> "step_$idx" }) { index, step ->
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.Top,
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(28.dp)
                                    .clip(CircleShape)
                                    .background(MaterialTheme.colorScheme.primary),
                                contentAlignment = Alignment.Center,
                            ) {
                                Text(
                                    text = "${index + 1}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = MaterialTheme.colorScheme.onPrimary,
                                )
                            }
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = step.title,
                                    style = MaterialTheme.typography.bodyLarge,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = step.body,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                    }
                }

                item(key = "tip") {
                    Surface(
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f),
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.primary.copy(alpha = 0.35f)),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            modifier = Modifier.padding(14.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp),
                        ) {
                            Text(
                                text = spec.tipTitle,
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.Bold,
                            )
                            Text(
                                text = spec.tipBody,
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface,
                            )
                        }
                    }
                }

                item(key = "faq_header") {
                    Text(
                        text = stringResource(MR.strings.nox_tut_faq_header),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier.padding(top = 4.dp),
                    )
                }

                itemsIndexed(spec.faqs, key = { idx, _ -> "faq_$idx" }) { idx, faq ->
                    ResponsiveFaqCard(
                        question = faq.question,
                        answer = faq.answer,
                        initiallyExpanded = idx == 0 &&
                            topic != NoxExclusiveTutorialTopic.TELEGRAM_CLOUD &&
                            topic != NoxExclusiveTutorialTopic.TELEGRAM_EXTENSION,
                    )
                }
            }
        }
    }
}

@Composable
private fun ResponsiveFaqCard(
    question: String,
    answer: String,
    initiallyExpanded: Boolean,
) {
    var expanded by remember { mutableStateOf(initiallyExpanded) }
    Surface(
        shape = RoundedCornerShape(14.dp),
        color = MaterialTheme.colorScheme.surfaceContainerHigh,
        modifier = Modifier
            .fillMaxWidth()
            .clickable { expanded = !expanded },
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .defaultMinSize(minHeight = 36.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = question,
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Outlined.ExpandLess else Icons.Outlined.ExpandMore,
                    contentDescription = null,
                )
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = answer,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}

@Composable
private fun tutorialSpecFor(topic: NoxExclusiveTutorialTopic): ExclusiveTutorialSpec = when (topic) {
    NoxExclusiveTutorialTopic.TRANSLATION -> ExclusiveTutorialSpec(
        headerTitle = stringResource(MR.strings.nox_tut_tr_header),
        heroTitle = stringResource(MR.strings.nox_tut_tr_hero_title),
        heroSubtitle = stringResource(MR.strings.nox_tut_tr_hero_subtitle),
        tipTitle = stringResource(MR.strings.nox_tut_tr_tip_title),
        tipBody = stringResource(MR.strings.nox_tut_tr_tip_body),
        icon = Icons.Outlined.Translate,
        steps = listOf(
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_tr_step1_title),
                body = stringResource(MR.strings.nox_tut_tr_step1_body),
            ),
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_tr_step2_title),
                body = stringResource(MR.strings.nox_tut_tr_step2_body),
            ),
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_tr_step3_title),
                body = stringResource(MR.strings.nox_tut_tr_step3_body),
            ),
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_tr_step4_title),
                body = stringResource(MR.strings.nox_tut_tr_step4_body),
            ),
        ),
        faqs = listOf(
            TutorialFaqSpec(
                question = stringResource(MR.strings.nox_tut_tr_faq1_q),
                answer = stringResource(MR.strings.nox_tut_tr_faq1_a),
            ),
            TutorialFaqSpec(
                question = stringResource(MR.strings.nox_tut_tr_faq2_q),
                answer = stringResource(MR.strings.nox_tut_tr_faq2_a),
            ),
        ),
    )

    NoxExclusiveTutorialTopic.TELEGRAM_CLOUD -> ExclusiveTutorialSpec(
        headerTitle = stringResource(MR.strings.nox_tut_tgc_header),
        heroTitle = stringResource(MR.strings.nox_tut_tgc_hero_title),
        heroSubtitle = stringResource(MR.strings.nox_tut_tgc_hero_subtitle),
        tipTitle = stringResource(MR.strings.nox_tut_tgc_tip_title),
        tipBody = stringResource(MR.strings.nox_tut_tgc_tip_body),
        icon = Icons.Outlined.CloudSync,
        steps = listOf(
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_tgc_step1_title),
                body = stringResource(MR.strings.nox_tut_tgc_step1_body),
            ),
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_tgc_step2_title),
                body = stringResource(MR.strings.nox_tut_tgc_step2_body),
            ),
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_tgc_step3_title),
                body = stringResource(MR.strings.nox_tut_tgc_step3_body),
            ),
        ),
        faqs = listOf(
            TutorialFaqSpec(
                question = stringResource(MR.strings.nox_tut_tgc_faq1_q),
                answer = stringResource(MR.strings.nox_tut_tgc_faq1_a),
            ),
            TutorialFaqSpec(
                question = stringResource(MR.strings.nox_tut_tgc_faq2_q),
                answer = stringResource(MR.strings.nox_tut_tgc_faq2_a),
            ),
        ),
    )

    NoxExclusiveTutorialTopic.TELEGRAM_EXTENSION -> ExclusiveTutorialSpec(
        headerTitle = stringResource(MR.strings.nox_tut_tge_header),
        heroTitle = stringResource(MR.strings.nox_tut_tge_hero_title),
        heroSubtitle = stringResource(MR.strings.nox_tut_tge_hero_subtitle),
        tipTitle = stringResource(MR.strings.nox_tut_tge_tip_title),
        tipBody = stringResource(MR.strings.nox_tut_tge_tip_body),
        icon = Icons.Outlined.Forum,
        steps = listOf(
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_tge_step1_title),
                body = stringResource(MR.strings.nox_tut_tge_step1_body),
            ),
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_tge_step2_title),
                body = stringResource(MR.strings.nox_tut_tge_step2_body),
            ),
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_tge_step3_title),
                body = stringResource(MR.strings.nox_tut_tge_step3_body),
            ),
        ),
        faqs = listOf(
            TutorialFaqSpec(
                question = stringResource(MR.strings.nox_tut_tge_faq1_q),
                answer = stringResource(MR.strings.nox_tut_tge_faq1_a),
            ),
        ),
    )

    NoxExclusiveTutorialTopic.DISCORD -> ExclusiveTutorialSpec(
        headerTitle = stringResource(MR.strings.nox_tut_dc_header),
        heroTitle = stringResource(MR.strings.nox_tut_dc_hero_title),
        heroSubtitle = stringResource(MR.strings.nox_tut_dc_hero_subtitle),
        tipTitle = stringResource(MR.strings.nox_tut_dc_tip_title),
        tipBody = stringResource(MR.strings.nox_tut_dc_tip_body),
        icon = Icons.Outlined.Shield,
        steps = listOf(
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_dc_step1_title),
                body = stringResource(MR.strings.nox_tut_dc_step1_body),
            ),
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_dc_step2_title),
                body = stringResource(MR.strings.nox_tut_dc_step2_body),
            ),
            TutorialStepSpec(
                title = stringResource(MR.strings.nox_tut_dc_step3_title),
                body = stringResource(MR.strings.nox_tut_dc_step3_body),
            ),
        ),
        faqs = listOf(
            TutorialFaqSpec(
                question = stringResource(MR.strings.nox_tut_dc_faq1_q),
                answer = stringResource(MR.strings.nox_tut_dc_faq1_a),
            ),
        ),
    )
}
