package eu.kanade.tachiyomi.ui.setting

import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.presentation.more.settings.screen.SettingsAppearanceScreen
import eu.kanade.presentation.more.settings.screen.SettingsDataScreen
import eu.kanade.presentation.more.settings.screen.SettingsMainScreen
import eu.kanade.presentation.more.settings.screen.SettingsTrackingScreen
import eu.kanade.presentation.more.settings.screen.about.AboutScreen
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import eu.kanade.presentation.util.DefaultNavigatorScreenTransition
import eu.kanade.presentation.util.LocalBackPress
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.isTabletUi
import tachiyomi.presentation.core.components.TwoPanelBox
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SettingsScreen(
    private val destination: Int? = null,
) : Screen() {

    constructor(destination: Destination) : this(destination.id)

    @Composable
    override fun Content() {
        val parentNavigator = LocalNavigator.currentOrThrow
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectAsState()
        val isBackgroundActive = backgroundStyle != AppBackgroundStyle.NONE
        CompositionLocalProvider(LocalNoxBackgroundActive provides isBackgroundActive) {
            NoxAppBackground(
                modifier = Modifier.fillMaxSize(),
                animationsOverride = if (parentNavigator.lastItem != this) false else null,
            ) {
                if (!isTabletUi()) {
                    Navigator(
                        screen = when (destination) {
                            Destination.About.id -> AboutScreen
                            Destination.DataAndStorage.id -> SettingsDataScreen
                            Destination.Tracking.id -> SettingsTrackingScreen
                            else -> SettingsMainScreen
                        },
                        onBackPressed = null,
                    ) {
                        val pop: () -> Unit = {
                            if (it.canPop) {
                                it.pop()
                            } else {
                                parentNavigator.pop()
                            }
                        }
                        CompositionLocalProvider(LocalBackPress provides pop) {
                            DefaultNavigatorScreenTransition(navigator = it)
                        }
                    }
                } else {
                    Navigator(
                        screen = when (destination) {
                            Destination.About.id -> AboutScreen
                            Destination.DataAndStorage.id -> SettingsDataScreen
                            Destination.Tracking.id -> SettingsTrackingScreen
                            else -> SettingsAppearanceScreen
                        },
                        onBackPressed = null,
                    ) {
                        val insets = WindowInsets.systemBars.only(WindowInsetsSides.Horizontal)
                        TwoPanelBox(
                            modifier = Modifier
                                .windowInsetsPadding(insets)
                                .consumeWindowInsets(insets),
                            startContent = {
                                CompositionLocalProvider(LocalBackPress provides parentNavigator::pop) {
                                    SettingsMainScreen.Content(twoPane = true)
                                }
                            },
                            endContent = { DefaultNavigatorScreenTransition(navigator = it) },
                        )
                    }
                }
            }
        }
    }

    sealed class Destination(val id: Int) {
        data object About : Destination(0)
        data object DataAndStorage : Destination(1)
        data object Tracking : Destination(2)
    }
}
