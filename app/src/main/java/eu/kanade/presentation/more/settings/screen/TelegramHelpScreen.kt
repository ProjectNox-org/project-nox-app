package eu.kanade.presentation.more.settings.screen

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import dev.icerock.moko.resources.StringResource
import eu.kanade.presentation.util.Screen
import tachiyomi.i18n.MR
import tachiyomi.i18n.tg_faq_1_a
import tachiyomi.i18n.tg_faq_1_q
import tachiyomi.i18n.tg_faq_2_a
import tachiyomi.i18n.tg_faq_2_q
import tachiyomi.i18n.tg_faq_3_a
import tachiyomi.i18n.tg_faq_3_q
import tachiyomi.i18n.tg_faq_4_a
import tachiyomi.i18n.tg_faq_4_q
import tachiyomi.i18n.tg_faq_5_a
import tachiyomi.i18n.tg_faq_5_q
import tachiyomi.i18n.tg_faq_6_a
import tachiyomi.i18n.tg_faq_6_q
import tachiyomi.i18n.tg_help_cloud_a
import tachiyomi.i18n.tg_help_cloud_q
import tachiyomi.i18n.tg_help_cloud_setup_a
import tachiyomi.i18n.tg_help_cloud_setup_q
import tachiyomi.i18n.tg_help_ext_a
import tachiyomi.i18n.tg_help_ext_q
import tachiyomi.i18n.tg_help_ext_steps_a
import tachiyomi.i18n.tg_help_ext_steps_q
import tachiyomi.i18n.tg_help_privacy_a
import tachiyomi.i18n.tg_help_privacy_q
import tachiyomi.i18n.tg_help_title
import tachiyomi.presentation.core.i18n.stringResource

enum class TelegramHelpTopic {
    CLOUD,
    EXTENSION,
}

class TelegramHelpScreen(
    private val initialTopic: TelegramHelpTopic? = null,
) : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val cloudItems = listOf(
            MR.strings.tg_help_cloud_q to MR.strings.tg_help_cloud_a,
            MR.strings.tg_help_cloud_setup_q to MR.strings.tg_help_cloud_setup_a,
        )
        val extItems = listOf(
            MR.strings.tg_help_ext_q to MR.strings.tg_help_ext_a,
            MR.strings.tg_help_ext_steps_q to MR.strings.tg_help_ext_steps_a,
            MR.strings.tg_help_privacy_q to MR.strings.tg_help_privacy_a,
        )
        val faqItems = listOf(
            MR.strings.tg_faq_1_q to MR.strings.tg_faq_1_a,
            MR.strings.tg_faq_2_q to MR.strings.tg_faq_2_a,
            MR.strings.tg_faq_3_q to MR.strings.tg_faq_3_a,
            MR.strings.tg_faq_4_q to MR.strings.tg_faq_4_a,
            MR.strings.tg_faq_5_q to MR.strings.tg_faq_5_a,
            MR.strings.tg_faq_6_q to MR.strings.tg_faq_6_a,
        )
        val sections = remember(initialTopic) {
            when (initialTopic) {
                TelegramHelpTopic.CLOUD -> cloudItems + faqItems + extItems
                TelegramHelpTopic.EXTENSION -> extItems + faqItems + cloudItems
                null -> cloudItems + extItems + faqItems
            }
        }
        val expandCount = when (initialTopic) {
            TelegramHelpTopic.CLOUD -> 2
            TelegramHelpTopic.EXTENSION -> 3
            null -> 5
        }

        Scaffold(
            topBar = {
                TopAppBar(
                    title = { Text(stringResource(MR.strings.tg_help_title)) },
                    navigationIcon = {
                        IconButton(onClick = { navigator.pop() }) {
                            Icon(Icons.AutoMirrored.Outlined.ArrowBack, contentDescription = null)
                        }
                    },
                )
            },
        ) { contentPadding ->
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(contentPadding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                itemsIndexed(sections, key = { idx, pair -> "${idx}_${pair.first}" }) { index, (qRes, aRes) ->
                    HelpExpandableCard(
                        titleRes = qRes,
                        bodyRes = aRes,
                        initiallyExpanded = index < expandCount,
                    )
                }
            }
        }
    }
}

@Composable
private fun HelpExpandableCard(
    titleRes: StringResource,
    bodyRes: StringResource,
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
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
            ) {
                Text(
                    text = stringResource(titleRes),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    modifier = Modifier.weight(1f),
                )
                Icon(
                    imageVector = if (expanded) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                )
            }
            AnimatedVisibility(visible = expanded) {
                Text(
                    text = stringResource(bodyRes),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
        }
    }
}
