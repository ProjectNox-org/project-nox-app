package eu.kanade.tachiyomi.ui.browse.extension

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.browse.ExtensionFilterScreen
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import kotlinx.coroutines.flow.collectLatest
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.i18n.MR
import tachiyomi.i18n.internal_error
import tachiyomi.i18n.label_animeextensions
import tachiyomi.i18n.label_extensions
import tachiyomi.i18n.label_novels
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

data class ExtensionFilterScreen(
    val type: ExtensionFilterType = ExtensionFilterType.MANGA,
) : Screen() {

    @Composable
    override fun Content() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow
        val viewModel = viewModel<ExtensionFilterViewModel>(
            factory = ExtensionFilterViewModel.Factory,
            extras = CreationExtras {
                set(ExtensionFilterViewModel.TYPE_KEY, type)
            },
        )
        val state by viewModel.state.collectAsState()

        val titleRes = when (type) {
            ExtensionFilterType.MANGA -> MR.strings.label_extensions
            ExtensionFilterType.ANIME -> MR.strings.label_animeextensions
            ExtensionFilterType.NOVEL -> MR.strings.label_novels
            ExtensionFilterType.STREAMING -> MR.strings.label_extensions
        }

        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectAsState()
        val isBackgroundActive = backgroundStyle != AppBackgroundStyle.NONE
        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
            NoxAppBackground(
                modifier = Modifier.fillMaxSize(),
                animationsOverride = if (navigator.lastItem != this) false else null,
            ) {
                ExtensionFilterScreen(
                    navigateUp = navigator::pop,
                    state = state,
                    onClickToggle = viewModel::toggle,
                    onAddRepository = { navigator.push(ExtensionStoresScreen()) },
                    onRefresh = viewModel::refresh,
                    titleRes = titleRes,
                )
            }
        }

        LaunchedEffect(Unit) {
            viewModel.events.collectLatest {
                when (it) {
                    ExtensionFilterEvent.FailedFetchingLanguages -> {
                        context.stringResource(MR.strings.internal_error)
                    }
                }
            }
        }
    }
}
