package eu.kanade.tachiyomi.ui.stats

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.more.stats.StatsScreenContent
import eu.kanade.presentation.more.stats.StatsScreenState
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.Screen
import tachiyomi.i18n.MR
import tachiyomi.i18n.label_stats
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.screens.LoadingScreen
import tachiyomi.presentation.core.util.collectAsState as collectPrefAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class StatsScreen : Screen() {

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow

        val viewModel = viewModel<StatsViewModel>()
        val state by viewModel.state.collectAsState()
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectPrefAsState()
        val isBackgroundActive = backgroundStyle != AppBackgroundStyle.NONE

        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
            NoxAppBackground(
                modifier = Modifier.fillMaxSize(),
                animationsOverride = if (navigator.lastItem != this) false else null,
            ) {
                Scaffold(
                    containerColor = if (isBackgroundActive) Color.Transparent else MaterialTheme.colorScheme.background,
                    topBar = { scrollBehavior ->
                        AppBar(
                            title = stringResource(MR.strings.label_stats),
                            navigateUp = navigator::pop,
                            scrollBehavior = scrollBehavior,
                            backgroundColor = if (isBackgroundActive) Color.Transparent else null,
                        )
                    },
                ) { paddingValues ->
                    if (state is StatsScreenState.Loading) {
                        LoadingScreen()
                        return@Scaffold
                    }

                    StatsScreenContent(
                        state = state as StatsScreenState.Success,
                        paddingValues = paddingValues,
                    )
                }
            }
        }
    }
}
