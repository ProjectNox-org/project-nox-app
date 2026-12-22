package eu.kanade.presentation.browse

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import eu.kanade.domain.extension.interactor.GetExtensionLanguages.Companion.getLanguageIconID
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionFilterState
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.i18n.MR
import tachiyomi.i18n.empty_screen
import tachiyomi.i18n.label_extensions
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen
import tachiyomi.i18n.label_novels

@Composable
fun ExtensionFilterScreen(
    navigateUp: () -> Unit,
    state: ExtensionFilterState.Success,
    onClickToggle: (String) -> Unit,
    titleRes: dev.icerock.moko.resources.StringResource = MR.strings.label_extensions,
) {
    Scaffold(
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(titleRes),
                navigateUp = navigateUp,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        if (state.isEmpty) {
            EmptyScreen(
                stringRes = MR.strings.empty_screen,
                modifier = Modifier.padding(contentPadding),
            )
            return@Scaffold
        }
        ExtensionFilterContent(
            contentPadding = contentPadding,
            state = state,
            onClickLang = onClickToggle,
            novels = titleRes == MR.strings.label_novels,
        )
    }
}

@Composable
private fun ExtensionFilterContent(
    contentPadding: PaddingValues,
    state: ExtensionFilterState.Success,
    onClickLang: (String) -> Unit,
    novels: Boolean,
) {
    val context = LocalContext.current
    val locale = ConfigurationCompat.getLocales(LocalConfiguration.current)[0]
    val labels = remember(state.languages, locale, novels, context) {
        extensionFilterLabels(state.languages, locale, novels) { lang ->
            val primaryName = LocaleHelper.getSourceDisplayName(lang, context)
            val endonym = LocaleHelper.getLocalizedDisplayName(lang)
                .takeIf { lang !in listOf("all", "other") && it.isNotBlank() && !it.equals(primaryName, ignoreCase = true) }
            if (endonym != null) "$primaryName ($endonym)" else primaryName
        }
    }
    LazyColumn(
        contentPadding = contentPadding,
        modifier = Modifier.padding(start = MaterialTheme.padding.small),
    ) {
        items(state.languages) { language ->
            Row(
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val iconResId = getLanguageIconID(language) ?: R.drawable.globe
                Icon(
                    painter = painterResource(id = iconResId),
                    tint = Color.Unspecified,
                    contentDescription = language,
                    modifier = Modifier
                        .width(48.dp)
                        .height(32.dp),
                )
                val canonicalLang = LocaleHelper.canonicalizeLanguageCode(language)
                SwitchPreferenceWidget(
                    modifier = Modifier.animateItem(),
                    title = labels.getValue(language),
                    checked = state.enabledLanguages.any { LocaleHelper.canonicalizeLanguageCode(it).equals(canonicalLang, ignoreCase = true) },
                    onCheckedChanged = { onClickLang(language) },
                )
            }
        }
    }
}
