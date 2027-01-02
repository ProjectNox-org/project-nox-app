package eu.kanade.presentation.browse

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Extension
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.core.os.ConfigurationCompat
import eu.kanade.domain.extension.interactor.GetExtensionLanguages.Companion.getLanguageIconID
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionFilterState
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionFilterType
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.i18n.MR
import tachiyomi.i18n.action_retry
import tachiyomi.i18n.action_webview_refresh
import tachiyomi.i18n.browse_media_anime
import tachiyomi.i18n.browse_media_manga
import tachiyomi.i18n.browse_media_novel
import tachiyomi.i18n.browse_media_streaming
import tachiyomi.i18n.ext_filter_add_repo
import tachiyomi.i18n.ext_filter_empty_desc
import tachiyomi.i18n.ext_filter_empty_title
import tachiyomi.i18n.ext_filter_error_title
import tachiyomi.i18n.ext_filter_manage_repos
import tachiyomi.i18n.ext_filter_no_langs_desc
import tachiyomi.i18n.ext_filter_no_langs_title
import tachiyomi.i18n.ext_filter_no_repos_desc
import tachiyomi.i18n.ext_filter_no_repos_title
import tachiyomi.i18n.label_extensions
import tachiyomi.i18n.label_novels
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen

@Composable
private fun categoryDisplayName(type: ExtensionFilterType): String = when (type) {
    ExtensionFilterType.MANGA -> stringResource(MR.strings.browse_media_manga)
    ExtensionFilterType.ANIME -> stringResource(MR.strings.browse_media_anime)
    ExtensionFilterType.NOVEL -> stringResource(MR.strings.browse_media_novel)
    ExtensionFilterType.STREAMING -> stringResource(MR.strings.browse_media_streaming)
}

@Composable
fun ExtensionFilterScreen(
    navigateUp: () -> Unit,
    state: ExtensionFilterState,
    onClickToggle: (String) -> Unit,
    onAddRepository: () -> Unit = {},
    onRefresh: () -> Unit = {},
    titleRes: dev.icerock.moko.resources.StringResource = MR.strings.label_extensions,
) {
    Scaffold(
        containerColor = if (LocalNoxBackgroundActive.current) Color.Transparent else MaterialTheme.colorScheme.background,
        topBar = { scrollBehavior ->
            AppBar(
                title = stringResource(titleRes),
                navigateUp = navigateUp,
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        when (state) {
            is ExtensionFilterState.Loading -> {
                LoadingScreen(modifier = Modifier.padding(contentPadding))
            }
            is ExtensionFilterState.NoRepositories -> {
                val cat = categoryDisplayName(state.type)
                ExtensionFilterEmptyState(
                    icon = Icons.Outlined.Extension,
                    title = stringResource(MR.strings.ext_filter_no_repos_title, cat),
                    description = stringResource(MR.strings.ext_filter_no_repos_desc, cat),
                    primaryLabel = stringResource(MR.strings.ext_filter_add_repo),
                    onPrimary = onAddRepository,
                    secondaryLabel = stringResource(MR.strings.action_webview_refresh),
                    onSecondary = onRefresh,
                    modifier = Modifier.padding(contentPadding),
                )
            }
            is ExtensionFilterState.EmptyCatalog -> {
                val cat = categoryDisplayName(state.type)
                ExtensionFilterEmptyState(
                    icon = Icons.Outlined.CloudOff,
                    title = stringResource(MR.strings.ext_filter_empty_title, cat),
                    description = stringResource(MR.strings.ext_filter_empty_desc),
                    primaryLabel = stringResource(MR.strings.action_webview_refresh),
                    onPrimary = onRefresh,
                    secondaryLabel = stringResource(MR.strings.ext_filter_manage_repos),
                    onSecondary = onAddRepository,
                    modifier = Modifier.padding(contentPadding),
                )
            }
            is ExtensionFilterState.Error -> {
                ExtensionFilterEmptyState(
                    icon = Icons.Outlined.ErrorOutline,
                    title = stringResource(MR.strings.ext_filter_error_title),
                    description = state.message,
                    primaryLabel = stringResource(MR.strings.action_retry),
                    onPrimary = onRefresh,
                    secondaryLabel = stringResource(MR.strings.ext_filter_manage_repos),
                    onSecondary = onAddRepository,
                    modifier = Modifier.padding(contentPadding),
                )
            }
            is ExtensionFilterState.Success -> {
                if (state.isEmpty) {
                    ExtensionFilterEmptyState(
                        icon = Icons.Outlined.CloudOff,
                        title = stringResource(MR.strings.ext_filter_no_langs_title),
                        description = stringResource(MR.strings.ext_filter_no_langs_desc),
                        primaryLabel = stringResource(MR.strings.ext_filter_add_repo),
                        onPrimary = onAddRepository,
                        secondaryLabel = stringResource(MR.strings.action_webview_refresh),
                        onSecondary = onRefresh,
                        modifier = Modifier.padding(contentPadding),
                    )
                } else {
                    ExtensionFilterContent(
                        contentPadding = contentPadding,
                        state = state,
                        onClickLang = onClickToggle,
                        novels = titleRes == MR.strings.label_novels,
                    )
                }
            }
        }
    }
}

@Composable
private fun ExtensionFilterEmptyState(
    icon: ImageVector,
    title: String,
    description: String,
    primaryLabel: String,
    onPrimary: () -> Unit,
    secondaryLabel: String,
    onSecondary: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier = modifier
            .fillMaxSize()
            .padding(horizontal = 28.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(56.dp),
        )
        Spacer(modifier = Modifier.height(16.dp))
        Text(
            text = title,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = description,
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            textAlign = TextAlign.Center,
        )
        Spacer(modifier = Modifier.height(20.dp))
        Button(onClick = onPrimary) {
            Text(text = primaryLabel)
        }
        Spacer(modifier = Modifier.height(8.dp))
        OutlinedButton(onClick = onSecondary) {
            Text(text = secondaryLabel)
        }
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
