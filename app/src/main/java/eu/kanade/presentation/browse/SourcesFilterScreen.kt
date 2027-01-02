package eu.kanade.presentation.browse

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.RestartAlt
import androidx.compose.material.icons.outlined.SortByAlpha
import androidx.compose.material3.Checkbox
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import eu.kanade.domain.source.interactor.SourceLanguageMatcher
import eu.kanade.domain.source.model.SourceFilterCategory
import eu.kanade.presentation.browse.components.BaseSourceItem
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.settings.widget.SwitchPreferenceWidget
import eu.kanade.tachiyomi.ui.browse.source.SourcesFilterViewModel
import eu.kanade.tachiyomi.util.system.LocaleHelper
import tachiyomi.domain.source.model.Source
import tachiyomi.i18n.MR
import tachiyomi.i18n.browse_media_anime
import tachiyomi.i18n.browse_media_novel
import tachiyomi.i18n.browse_media_streaming
import tachiyomi.i18n.browse_reset_defaults
import tachiyomi.i18n.browse_sort_action
import tachiyomi.i18n.browse_sort_language
import tachiyomi.i18n.browse_sort_prefix
import tachiyomi.i18n.browse_sources_filter_title_fmt
import tachiyomi.i18n.label_sources
import tachiyomi.i18n.source_filter_empty_screen
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.graphics.Color
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import tachiyomi.presentation.core.components.FastScrollLazyColumn
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.EmptyScreen

@Composable
fun SourcesFilterScreen(
    navigateUp: () -> Unit,
    state: SourcesFilterViewModel.State.Success,
    onClickLanguage: (String) -> Unit,
    onClickSource: (Source) -> Unit,
    onCycleSort: () -> Unit = {},
    onResetDefaults: () -> Unit = {},
) {
    val sortLabel = when (state.sortMode) {
        "name_desc" -> "Z → A"
        "lang_asc" -> stringResource(MR.strings.browse_sort_language)
        else -> "A → Z"
    }
    val baseSourcesTitle = stringResource(MR.strings.label_sources)
    val title = when (state.category) {
        SourceFilterCategory.ANIME -> stringResource(MR.strings.browse_sources_filter_title_fmt, baseSourcesTitle, stringResource(MR.strings.browse_media_anime))
        SourceFilterCategory.NOVEL -> stringResource(MR.strings.browse_sources_filter_title_fmt, baseSourcesTitle, stringResource(MR.strings.browse_media_novel))
        SourceFilterCategory.STREAMING -> stringResource(MR.strings.browse_sources_filter_title_fmt, baseSourcesTitle, stringResource(MR.strings.browse_media_streaming))
        SourceFilterCategory.MANGA -> baseSourcesTitle
    }
    Scaffold(
        containerColor = if (LocalNoxBackgroundActive.current) Color.Transparent else MaterialTheme.colorScheme.background,
        topBar = { scrollBehavior ->
            AppBar(
                title = title,
                subtitle = stringResource(MR.strings.browse_sort_prefix, sortLabel),
                navigateUp = navigateUp,
                actions = {
                    AppBar.Action(
                        title = stringResource(MR.strings.browse_sort_action, sortLabel),
                        icon = Icons.Outlined.SortByAlpha,
                        onClick = onCycleSort,
                    )
                    AppBar.Action(
                        title = stringResource(MR.strings.browse_reset_defaults),
                        icon = Icons.Outlined.RestartAlt,
                        onClick = onResetDefaults,
                    )
                },
                scrollBehavior = scrollBehavior,
            )
        },
    ) { contentPadding ->
        if (state.isEmpty) {
            EmptyScreen(
                stringRes = MR.strings.source_filter_empty_screen,
                modifier = Modifier.padding(contentPadding),
            )
            return@Scaffold
        }
        SourcesFilterContent(
            contentPadding = contentPadding,
            state = state,
            onClickLanguage = onClickLanguage,
            onClickSource = onClickSource,
        )
    }
}

@Composable
private fun SourcesFilterContent(
    contentPadding: PaddingValues,
    state: SourcesFilterViewModel.State.Success,
    onClickLanguage: (String) -> Unit,
    onClickSource: (Source) -> Unit,
) {
    FastScrollLazyColumn(
        contentPadding = contentPadding,
    ) {
        state.items.forEach { (language, sources) ->
            val enabled = SourceLanguageMatcher.matchesInstalledSource(
                sourceLang = language,
                enabledLanguages = state.enabledLanguages,
            )
            item(
                key = language,
                contentType = "source-filter-header",
            ) {
                SourcesFilterHeader(
                    modifier = Modifier.animateItem(),
                    language = language,
                    enabled = enabled,
                    onClickItem = onClickLanguage,
                )
            }
            if (enabled) {
                items(
                    items = sources,
                    key = { "source-filter-${it.key()}" },
                    contentType = { "source-filter-item" },
                ) { source ->
                    SourcesFilterItem(
                        modifier = Modifier.animateItem(),
                        source = source,
                        enabled = "${source.id}" !in state.disabledSources,
                        onClickItem = onClickSource,
                    )
                }
            }
        }
    }
}

@Composable
private fun SourcesFilterHeader(
    language: String,
    enabled: Boolean,
    onClickItem: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    SwitchPreferenceWidget(
        modifier = modifier,
        title = LocaleHelper.getSourceDisplayName(language, LocalContext.current),
        checked = enabled,
        onCheckedChanged = { onClickItem(language) },
    )
}

@Composable
private fun SourcesFilterItem(
    source: Source,
    enabled: Boolean,
    onClickItem: (Source) -> Unit,
    modifier: Modifier = Modifier,
) {
    BaseSourceItem(
        modifier = modifier,
        source = source,
        showLanguageInContent = false,
        onClickItem = { onClickItem(source) },
        action = {
            Checkbox(checked = enabled, onCheckedChange = null)
        },
    )
}
