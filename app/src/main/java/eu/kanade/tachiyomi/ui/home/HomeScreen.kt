package eu.kanade.tachiyomi.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInVertically
import androidx.compose.animation.slideOutVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.exclude
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import eu.kanade.presentation.layout.LocalHomeBottomBarPadding
import eu.kanade.presentation.layout.LocalHomeBottomBarScrollConnection
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRailDefaults
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateListOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.toMutableStateList
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.fastForEach
import androidx.compose.ui.zIndex
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.currentOrThrow
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabNavigator
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.AppBackgroundStyle
import eu.kanade.domain.ui.model.AppLayoutStyle
import eu.kanade.presentation.components.GlobalProgressBanner
import eu.kanade.presentation.layout.HomeChromeLayout
import eu.kanade.presentation.layout.LocalAppLayoutStyle
import eu.kanade.presentation.layout.LocalOpenYokaiOverflow
import eu.kanade.presentation.more.YokaiOverflowDialog
import eu.kanade.presentation.theme.LocalAppTheme
import eu.kanade.presentation.theme.isNoxBrandTheme
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
import tachiyomi.presentation.core.components.material.LocalScreenBackdrop
import eu.kanade.presentation.util.Screen
import eu.kanade.presentation.util.isTabletUi
import eu.kanade.tachiyomi.data.GlobalProgressBus
import eu.kanade.tachiyomi.data.discord.DiscordAppScreen
import eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager
import eu.kanade.tachiyomi.ui.browse.BrowseTab
import eu.kanade.tachiyomi.ui.category.CategoryScreen
import eu.kanade.tachiyomi.ui.download.DownloadQueueScreen
import eu.kanade.tachiyomi.ui.history.HistoryTab
import eu.kanade.tachiyomi.ui.library.LibraryTab
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.more.MoreTab
import eu.kanade.tachiyomi.ui.recents.RecentsTab
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import tachiyomi.presentation.core.theme.active
import eu.kanade.tachiyomi.ui.stats.StatsScreen
import eu.kanade.tachiyomi.ui.updates.UpdatesTab
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import soup.compose.material.motion.animation.materialFadeThroughIn
import soup.compose.material.motion.animation.materialFadeThroughOut
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.notification_chapters_generic
import tachiyomi.i18n.update_check_notification_ext_updates
import tachiyomi.presentation.core.components.material.NavigationBar
import tachiyomi.presentation.core.components.material.NavigationRail
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.i18n.pluralStringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.UUID

object HomeScreen : Screen() {

    private val librarySearchEvent = Channel<String>(Channel.UNLIMITED)
    private val openTabEvent = Channel<Tab>(Channel.UNLIMITED)
    private val showBottomNavEvent = Channel<Boolean>(Channel.UNLIMITED)

    @Suppress("ConstPropertyName")
    private const val TabFadeDuration = 200

    @Suppress("ConstPropertyName")
    private const val TabNavigatorKey = "HomeTabs"

    private val TABS = listOf(
        LibraryTab,
        UpdatesTab,
        HistoryTab,
        BrowseTab,
        MoreTab,
    )

    private val YOKAI_TABS = listOf(
        LibraryTab,
        RecentsTab,
        BrowseTab,
    )

    @Composable
    override fun Content() {
        val navigator = LocalNavigator.currentOrThrow
        val uiPreferences = remember { Injekt.get<UiPreferences>() }
        val basePreferences = remember { Injekt.get<BasePreferences>() }
        val layoutStyle by uiPreferences.layoutStyle.collectAsState()
        val moveHistoryToMore by uiPreferences.moveHistoryToMore.collectAsState()
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectAsState()
        val isBackgroundActive = backgroundStyle != AppBackgroundStyle.NONE
        val activeTabs = when {
            layoutStyle == AppLayoutStyle.YOKAI -> YOKAI_TABS
            moveHistoryToMore -> TABS.filterNot { it == HistoryTab }
            else -> TABS
        }

        var showYokaiOverflow by remember { mutableStateOf(false) }
        val downloadedOnly by basePreferences.downloadedOnly.collectAsState()
        val incognitoMode by basePreferences.incognitoMode.collectAsState()

        TabNavigator(
            tab = LibraryTab,
            key = TabNavigatorKey,
        ) { tabNavigator ->
            LaunchedEffect(tabNavigator.current, incognitoMode) {
                val appScreen = when (tabNavigator.current) {
                    LibraryTab -> DiscordAppScreen.LIBRARY
                    UpdatesTab, RecentsTab -> DiscordAppScreen.UPDATES
                    HistoryTab -> DiscordAppScreen.HISTORY
                    BrowseTab -> DiscordAppScreen.BROWSE
                    MoreTab -> DiscordAppScreen.MORE
                    else -> DiscordAppScreen.LIBRARY
                }
                kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                    DiscordRichPresenceManager.updateAppNavigationIfEnabled(appScreen, isIncognito = incognitoMode)
                }
            }
            LaunchedEffect(layoutStyle, moveHistoryToMore) {
                if (layoutStyle == AppLayoutStyle.YOKAI &&
                    (
                        tabNavigator.current == UpdatesTab || tabNavigator.current == HistoryTab ||
                            tabNavigator.current == MoreTab
                        )
                ) {
                    if (tabNavigator.current == HistoryTab) RecentsTab.selectHistory() else RecentsTab.selectUpdates()
                    tabNavigator.current = if (tabNavigator.current == MoreTab) LibraryTab else RecentsTab
                } else if (layoutStyle != AppLayoutStyle.YOKAI && tabNavigator.current == RecentsTab) {
                    tabNavigator.current = UpdatesTab
                } else if (layoutStyle != AppLayoutStyle.YOKAI && moveHistoryToMore && tabNavigator.current == HistoryTab) {
                    tabNavigator.current = LibraryTab
                }
            }

            // Provide usable navigator, layout style, and background state to content screen
            CompositionLocalProvider(
                LocalNavigator provides navigator,
                LocalAppLayoutStyle provides layoutStyle,
                LocalNoxBackgroundActive provides isBackgroundActive,
                LocalOpenYokaiOverflow provides (
                    if (layoutStyle == AppLayoutStyle.YOKAI) {
                        { showYokaiOverflow = true }
                    } else {
                        null
                    }
                    ),
            ) {
                NoxAppBackground(
                    modifier = Modifier.fillMaxSize(),
                    animationsOverride = if (navigator.lastItem != HomeScreen) false else null,
                ) {
                    val tabletUi = isTabletUi()
                    val scrollTracker = remember { HomeChromeLayout.HomeBottomBarScrollTracker() }
                    val scrollBottomNavVisibleState = remember { mutableStateOf(true) }
                    val forceShowBottomNavState = produceState(initialValue = true) {
                        showBottomNavEvent.receiveAsFlow().collectLatest { value = it }
                    }
                    LaunchedEffect(tabNavigator.current) {
                        scrollTracker.reset()
                        scrollBottomNavVisibleState.value = true
                    }
                    val homeScrollConnection = remember(scrollTracker) {
                        object : NestedScrollConnection {
                            override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                                val nextVisible = scrollTracker.onPreScroll(available.y)
                                if (nextVisible != scrollBottomNavVisibleState.value) {
                                    scrollBottomNavVisibleState.value = nextVisible
                                }
                                return Offset.Zero
                            }

                            override fun onPostScroll(
                                consumed: Offset,
                                available: Offset,
                                source: NestedScrollSource,
                            ): Offset {
                                val nextVisible = scrollTracker.onPostScroll(consumed.y, available.y)
                                if (nextVisible != scrollBottomNavVisibleState.value) {
                                    scrollBottomNavVisibleState.value = nextVisible
                                }
                                return Offset.Zero
                            }
                        }
                    }

                    val navBarBottomInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
                    val density = LocalDensity.current
                    val defaultClearance = HomeChromeLayout.floatingOverlayBottomClearance(
                        layoutStyle = layoutStyle,
                        isTablet = tabletUi,
                        navBarBottomInset = navBarBottomInset,
                    )
                    var measuredBarHeightDp by remember(layoutStyle, tabletUi) { mutableStateOf(0.dp) }
                    val bottomBarOverlayClearance = if (tabletUi) {
                        0.dp
                    } else {
                        maxOf(defaultClearance, measuredBarHeightDp)
                    }

                    val screenBackdrop = LocalScreenBackdrop.current
                    Box(modifier = Modifier.fillMaxSize()) {
                        if (screenBackdrop != null) {
                            Box(modifier = Modifier.fillMaxSize().zIndex(-1f)) {
                                screenBackdrop()
                            }
                        }
                        CompositionLocalProvider(LocalScreenBackdrop provides null) {
                        Scaffold(
                            modifier = Modifier.zIndex(0f),
                            containerColor = Color.Transparent,
                            drawBackdrop = false,
                            startBar = {
                                if (tabletUi) {
                                    NavigationRail(
                                        modifier = Modifier.statusBarsPadding(),
                                        windowInsets = NavigationRailDefaults.windowInsets.exclude(WindowInsets.statusBars),
                                    ) {
                                        activeTabs.fastForEach {
                                            NavigationRailItem(it)
                                        }
                                    }
                                }
                            },
                            bottomBar = {
                                if (tabletUi) {
                                    val selectionActive by selectionModeActiveFlow.collectAsState()
                                    val globalProgress by GlobalProgressBus.state.collectAsState()
                                    if (!selectionActive) {
                                        globalProgress?.let { progress ->
                                            Box(
                                                modifier = Modifier.windowInsetsPadding(
                                                    NavigationBarDefaults.windowInsets,
                                                ),
                                            ) {
                                                GlobalProgressBanner(state = progress)
                                            }
                                        }
                                    }
                                }
                            },
                            contentWindowInsets = WindowInsets(0),
                        ) { contentPadding ->
                            CompositionLocalProvider(
                                LocalHomeBottomBarPadding provides bottomBarOverlayClearance,
                                LocalHomeBottomBarScrollConnection provides if (tabletUi) null else homeScrollConnection,
                            ) {
                                Box(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .padding(
                                            // Tablet NavigationRail sits in startBar; phone renders edge-to-edge so
                                            // lists scroll naturally behind the floating pill without bottom clipping.
                                            start = contentPadding.calculateStartPadding(LocalLayoutDirection.current),
                                            top = contentPadding.calculateTopPadding(),
                                            end = contentPadding.calculateEndPadding(LocalLayoutDirection.current),
                                            bottom = if (tabletUi) contentPadding.calculateBottomPadding() else 0.dp,
                                        )
                                        .consumeWindowInsets(contentPadding),
                                ) {
                                    val tabScopeKey = rememberSaveable { UUID.randomUUID().toString() }
                                    val visitedTabKeys = rememberSaveable(
                                        tabScopeKey,
                                        saver = listSaver(
                                            save = { it.toList() },
                                            restore = { it.toMutableStateList() },
                                        ),
                                    ) {
                                        mutableStateListOf(tabNavigator.current.key)
                                    }
                                    val currentTabKey = tabNavigator.current.key
                                    LaunchedEffect(currentTabKey) {
                                        if (currentTabKey !in visitedTabKeys) {
                                            visitedTabKeys.add(currentTabKey)
                                        }
                                    }
                                    // Lazy-mounted keep-alive tab host: avoids cold-recreating tab trees and
                                    // blending two full-screen layers on every click. Inactive tabs skip measure,
                                    // placement, draw, touch, and semantics with zero GPU overdraw.
                                    Box(modifier = Modifier.fillMaxSize()) {
                                        activeTabs.fastForEach { tab ->
                                            if (tab.key in visitedTabKeys || tab.key == currentTabKey) {
                                                val isActive = tab.key == currentTabKey
                                                key(tab.key) {
                                                    Box(
                                                        modifier = Modifier
                                                            .fillMaxSize()
                                                            .layout { measurable, constraints ->
                                                                if (isActive) {
                                                                    val placeable = measurable.measure(constraints)
                                                                    layout(placeable.width, placeable.height) {
                                                                        placeable.place(0, 0)
                                                                    }
                                                                } else {
                                                                    layout(0, 0) {}
                                                                }
                                                            },
                                                    ) {
                                                        tabNavigator.saveableState(
                                                            key = "tab:${tab.key}:$tabScopeKey",
                                                            tab = tab,
                                                        ) {
                                                            tab.Content()
                                                        }
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (!tabletUi) {
                            HomeBottomBarOverlay(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .zIndex(2f)
                                    .onGloballyPositioned { coords ->
                                        val hDp = with(density) { coords.size.height.toDp() }
                                        if (hDp > 0.dp && hDp != measuredBarHeightDp) {
                                            measuredBarHeightDp = hDp
                                        }
                                    }
                                    .graphicsLayer {},
                                scrollBottomNavVisibleState = scrollBottomNavVisibleState,
                                forceShowBottomNavState = forceShowBottomNavState,
                                layoutStyle = layoutStyle,
                                activeTabs = activeTabs,
                            )
                        }
                        }
                    }

                    if (showYokaiOverflow) {
                        YokaiOverflowDialog(
                            downloadedOnly = downloadedOnly,
                            onDownloadedOnlyChange = { basePreferences.downloadedOnly.set(it) },
                            incognitoMode = incognitoMode,
                            onIncognitoModeChange = { basePreferences.incognitoMode.set(it) },
                            onClickShowcase = {
                                navigator.push(eu.kanade.tachiyomi.ui.profile.NoxShowcaseScreen())
                            },
                            onClickDuplicates = {
                                navigator.push(eu.kanade.tachiyomi.ui.library.duplicates.GlobalDuplicatesScreen())
                            },
                            onClickDownloadQueue = { navigator.push(DownloadQueueScreen) },
                            onClickTranslationQueue = {
                                navigator.push(eu.kanade.tachiyomi.ui.translation.TranslationQueueScreen)
                            },
                            onClickCategories = { navigator.push(CategoryScreen()) },
                            onClickStats = { navigator.push(StatsScreen()) },
                            onClickDataAndStorage = {
                                navigator.push(SettingsScreen(SettingsScreen.Destination.DataAndStorage))
                            },
                            onClickNoxSync = { navigator.push(eu.kanade.tachiyomi.ui.more.NoxSyncScreen()) },
                            onClickSettings = { navigator.push(SettingsScreen()) },
                            onClickSupportUs = { navigator.push(mihon.feature.support.SupportUsScreen()) },
                            onClickAbout = { navigator.push(SettingsScreen(SettingsScreen.Destination.About)) },
                            onDismissRequest = { showYokaiOverflow = false },
                        )
                    }

                    // Adendo 12 Sec. 5: One-time category customization popup after onboarding.
                    // Latch visibility in `showCategoryPopupThisSession` so flipping the persisted pref
                    // immediately on display does NOT auto-dismiss the AlertDialog on the next frame!
                    val shownOnboardingFlow by basePreferences.shownOnboardingFlow.collectAsState()
                    val categoryPopupShown by uiPreferences.categoryCustomizationPopupShown.collectAsState()
                    var showCategoryPopupThisSession by rememberSaveable { mutableStateOf(false) }
                    LaunchedEffect(shownOnboardingFlow, categoryPopupShown) {
                        if (shownOnboardingFlow && !categoryPopupShown && !showCategoryPopupThisSession) {
                            showCategoryPopupThisSession = true
                            // Persist immediately on display so Back, tap outside, force-stop, or crash counts as shown.
                            uiPreferences.categoryCustomizationPopupShown.set(true)
                        }
                    }
                    if (showCategoryPopupThisSession) {
                        androidx.compose.material3.AlertDialog(
                            onDismissRequest = { showCategoryPopupThisSession = false },
                            title = { Text("Personalize sua experiência") },
                            text = {
                                Text(
                                    "O Project Nox agora conta com quatro categorias visíveis por padrão: Mangás, Animes, Light Novels e Streaming. Você pode ocultar qualquer uma delas sem perder dados em Configurações → Aparência → Navegação e visibilidade.",
                                )
                            },
                            confirmButton = {
                                androidx.compose.material3.TextButton(
                                    onClick = {
                                        showCategoryPopupThisSession = false
                                        navigator.push(SettingsScreen(SettingsScreen.Destination.Appearance))
                                    },
                                ) {
                                    Text("Personalizar agora")
                                }
                            },
                            dismissButton = {
                                androidx.compose.material3.TextButton(
                                    onClick = { showCategoryPopupThisSession = false },
                                ) {
                                    Text("Entendi")
                                }
                            },
                        )
                    }
                }
            }

            val goToLibraryTab = { tabNavigator.current = LibraryTab }

            BackHandler(enabled = tabNavigator.current != LibraryTab, onBack = goToLibraryTab)

            LaunchedEffect(tabNavigator.current) {
                showBottomNav(true)
            }

            LaunchedEffect(Unit) {
                launch {
                    librarySearchEvent.receiveAsFlow().collectLatest {
                        goToLibraryTab()
                        LibraryTab.search(it)
                    }
                }
                launch {
                    openTabEvent.receiveAsFlow().collectLatest {
                        val currentLayout = uiPreferences.layoutStyle.get()
                        tabNavigator.current = when (it) {
                            is Tab.Library -> LibraryTab
                            Tab.Updates -> if (currentLayout == AppLayoutStyle.YOKAI) {
                                RecentsTab.selectUpdates()
                                RecentsTab
                            } else {
                                UpdatesTab
                            }
                            Tab.History -> if (currentLayout == AppLayoutStyle.YOKAI) {
                                RecentsTab.selectHistory()
                                RecentsTab
                            } else {
                                HistoryTab
                            }
                            is Tab.Browse -> {
                                if (it.toExtensions) {
                                    BrowseTab.showExtension()
                                }
                                BrowseTab
                            }
                            is Tab.More -> if (currentLayout == AppLayoutStyle.YOKAI) {
                                LibraryTab
                            } else {
                                MoreTab
                            }
                        }

                        if (it is Tab.Library && it.mangaIdToOpen != null) {
                            navigator.push(MangaScreen(it.mangaIdToOpen))
                        }
                        if (it is Tab.More && it.toDownloads) {
                            navigator.push(DownloadQueueScreen)
                        }
                    }
                }
            }
        }
    }

    @Composable
    private fun HomeBottomBarOverlay(
        modifier: Modifier,
        scrollBottomNavVisibleState: State<Boolean>,
        forceShowBottomNavState: State<Boolean>,
        layoutStyle: AppLayoutStyle,
        activeTabs: List<eu.kanade.presentation.util.Tab>,
    ) {
        val globalProgress by GlobalProgressBus.state.collectAsState()
        val selectionActive by selectionModeActiveFlow.collectAsState()
        val effectiveBottomNavVisible = scrollBottomNavVisibleState.value && forceShowBottomNavState.value
        Column(
            modifier = modifier.fillMaxWidth(),
        ) {
            if (!selectionActive) {
                globalProgress?.let { progress ->
                    Box(
                        modifier = if (!effectiveBottomNavVisible) {
                            Modifier.windowInsetsPadding(
                                WindowInsets.navigationBars.only(
                                    WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal,
                                ),
                            )
                        } else {
                            Modifier.windowInsetsPadding(
                                WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal),
                            )
                        },
                    ) {
                        GlobalProgressBanner(state = progress)
                    }
                }
            }
            AnimatedVisibility(
                visible = effectiveBottomNavVisible,
                enter = slideInVertically(
                    animationSpec = tween(durationMillis = 220),
                    initialOffsetY = { it },
                ) + fadeIn(animationSpec = tween(durationMillis = 180)),
                exit = slideOutVertically(
                    animationSpec = tween(durationMillis = 200),
                    targetOffsetY = { it },
                ) + fadeOut(animationSpec = tween(durationMillis = 150)),
            ) {
                HomeBottomBar(
                    layoutStyle = layoutStyle,
                    tabs = activeTabs,
                )
            }
        }
    }

    @Composable
    private fun HomeBottomBar(
        layoutStyle: AppLayoutStyle,
        tabs: List<eu.kanade.presentation.util.Tab>,
    ) {
        val glassEnabled = tachiyomi.presentation.core.components.material.LocalGlassEnabled.current
        val screenWidthDp = LocalConfiguration.current.screenWidthDp
        when (layoutStyle) {
            AppLayoutStyle.NOX -> {
                // Floating pill bottom bar with optional Liquid Glass surface (Yōmotsu v0.24.0, Apache-2.0)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    MaterialTheme.colorScheme.background.copy(alpha = 0.92f),
                                    MaterialTheme.colorScheme.background,
                                ),
                            ),
                        )
                        .windowInsetsPadding(
                            WindowInsets.navigationBars.only(
                                WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal,
                            ),
                        )
                        .padding(
                            start = if (screenWidthDp < 380) 10.dp else 16.dp,
                            end = if (screenWidthDp < 380) 10.dp else 16.dp,
                            bottom = 10.dp,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .border(
                                width = 1.dp,
                                brush = Brush.verticalGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.onSurface.copy(alpha = if (glassEnabled) 0.22f else 0.12f),
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.38f),
                                    ),
                                ),
                                shape = RoundedCornerShape(32.dp),
                            ),
                        shape = RoundedCornerShape(32.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = 0.dp,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 68.dp)
                                .selectableGroup(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            tabs.fastForEach {
                                NavigationBarItem(tab = it, alwaysShowLabel = false)
                            }
                        }
                    }
                }
            }
            AppLayoutStyle.TADAMI -> {
                // Aurora-style translucent floating glass capsule
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(
                            Brush.verticalGradient(
                                colors = listOf(
                                    Color.Transparent,
                                    MaterialTheme.colorScheme.background.copy(alpha = 0.92f),
                                    MaterialTheme.colorScheme.background,
                                ),
                            ),
                        )
                        .windowInsetsPadding(
                            WindowInsets.navigationBars.only(
                                WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal,
                            ),
                        )
                        .padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth(),
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainer,
                        tonalElevation = 0.dp,
                        border = BorderStroke(
                            width = 1.dp,
                            brush = Brush.horizontalGradient(
                                listOf(
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                                    MaterialTheme.colorScheme.tertiary.copy(alpha = 0.30f),
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.45f),
                                ),
                            ),
                        ),
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .heightIn(min = 66.dp)
                                .selectableGroup(),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            tabs.fastForEach {
                                NavigationBarItem(tab = it, alwaysShowLabel = true)
                            }
                        }
                    }
                }
            }
            AppLayoutStyle.YOKAI -> {
                // Compact 3-tab docked Material 3 navigation bar
                NavigationBar {
                    tabs.fastForEach {
                        NavigationBarItem(tab = it, alwaysShowLabel = true)
                    }
                }
            }
            AppLayoutStyle.KOMIKKU -> {
                // Full-width docked Material 3 navigation bar with labels
                NavigationBar {
                    tabs.fastForEach {
                        NavigationBarItem(tab = it, alwaysShowLabel = true)
                    }
                }
            }
            AppLayoutStyle.MIHON -> {
                // Classic Mihon docked Material 3 navigation bar
                NavigationBar {
                    tabs.fastForEach {
                        NavigationBarItem(tab = it, alwaysShowLabel = false)
                    }
                }
            }
        }
    }

    @Composable
    private fun RowScope.NavigationBarItem(
        tab: eu.kanade.presentation.util.Tab,
        alwaysShowLabel: Boolean = false,
        // Five tabs share the bar width; labelLarge truncated "Atualizações" on phones.
        labelStyle: TextStyle = MaterialTheme.typography.labelSmall,
    ) {
        val tabNavigator = LocalTabNavigator.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val selected = tabNavigator.current::class == tab::class
        val currentAppTheme = LocalAppTheme.current
        val activeLabelColor = MaterialTheme.colorScheme.active
        val selectedIconColor = if (isNoxBrandTheme(currentAppTheme)) {
            activeLabelColor
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        }
        val fontScale = LocalDensity.current.fontScale
        val screenWidthDp = LocalConfiguration.current.screenWidthDp
        val largeFontCompact = fontScale >= 1.3f && screenWidthDp < 480
        val adaptiveAlwaysShowLabel = if (alwaysShowLabel && largeFontCompact && !selected) {
            false
        } else {
            alwaysShowLabel
        }
        val itemWeight = when {
            largeFontCompact -> if (selected) (if (fontScale >= 1.75f) 2.5f else 2.0f) else 0.75f
            !adaptiveAlwaysShowLabel && screenWidthDp < 420 -> if (selected) 1.85f else 0.78f
            else -> 1f
        }
        NavigationBarItem(
            selected = selected,
            modifier = Modifier.weight(itemWeight),
            onClick = {
                if (!selected) {
                    tabNavigator.current = tab
                } else {
                    scope.launch { tab.onReselect(navigator) }
                }
            },
            icon = { NavigationIconItem(tab) },
            label = {
                Text(
                    text = tab.options.title,
                    style = labelStyle,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            colors = NavigationBarItemDefaults.colors(
                selectedTextColor = activeLabelColor,
                selectedIconColor = selectedIconColor,
                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
            ),
            alwaysShowLabel = adaptiveAlwaysShowLabel,
        )
    }

    @Composable
    fun NavigationRailItem(tab: eu.kanade.presentation.util.Tab) {
        val tabNavigator = LocalTabNavigator.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val selected = tabNavigator.current::class == tab::class
        val currentAppTheme = LocalAppTheme.current
        val activeLabelColor = MaterialTheme.colorScheme.active
        val selectedIconColor = if (isNoxBrandTheme(currentAppTheme)) {
            activeLabelColor
        } else {
            MaterialTheme.colorScheme.onPrimaryContainer
        }
        NavigationRailItem(
            selected = selected,
            onClick = {
                if (!selected) {
                    tabNavigator.current = tab
                } else {
                    scope.launch { tab.onReselect(navigator) }
                }
            },
            icon = { NavigationIconItem(tab) },
            label = {
                Text(
                    text = tab.options.title,
                    style = MaterialTheme.typography.labelSmall,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    textAlign = TextAlign.Center,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            colors = NavigationRailItemDefaults.colors(
                selectedTextColor = activeLabelColor,
                selectedIconColor = selectedIconColor,
                indicatorColor = MaterialTheme.colorScheme.primaryContainer,
            ),
            alwaysShowLabel = false,
        )
    }

    @Composable
    private fun NavigationIconItem(tab: eu.kanade.presentation.util.Tab) {
        BadgedBox(
            badge = {
                when {
                    tab is UpdatesTab -> {
                        val count by produceState(initialValue = 0) {
                            val pref = Injekt.get<LibraryPreferences>()
                            combine(
                                pref.newShowUpdatesCount.changes(),
                                pref.newUpdatesCount.changes(),
                            ) { show, count -> if (show) count else 0 }
                                .collectLatest { value = it }
                        }
                        if (count > 0) {
                            val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                            Badge(
                                containerColor = if (isDark) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                                contentColor = if (isDark) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onError,
                            ) {
                                val desc = pluralStringResource(
                                    MR.plurals.notification_chapters_generic,
                                    count = count,
                                    count,
                                )
                                Text(
                                    text = count.toString(),
                                    modifier = Modifier.semantics { contentDescription = desc },
                                )
                            }
                        }
                    }
                    BrowseTab::class.isInstance(tab) -> {
                        val count by produceState(initialValue = 0) {
                            Injekt.get<SourcePreferences>().extensionUpdatesCount.changes()
                                .collectLatest { value = it }
                        }
                        if (count > 0) {
                            val isDark = MaterialTheme.colorScheme.surface.luminance() < 0.5f
                            Badge(
                                containerColor = if (isDark) MaterialTheme.colorScheme.tertiary else MaterialTheme.colorScheme.error,
                                contentColor = if (isDark) MaterialTheme.colorScheme.onTertiary else MaterialTheme.colorScheme.onError,
                            ) {
                                val desc = pluralStringResource(
                                    MR.plurals.update_check_notification_ext_updates,
                                    count = count,
                                    count,
                                )
                                Text(
                                    text = count.toString(),
                                    modifier = Modifier.semantics { contentDescription = desc },
                                )
                            }
                        }
                    }
                }
            },
        ) {
            Icon(
                painter = tab.options.icon!!,
                contentDescription = tab.options.title,
            )
        }
    }

    fun search(query: String) {
        librarySearchEvent.trySend(query)
    }

    fun openTab(tab: Tab) {
        openTabEvent.trySend(tab)
    }

    fun showBottomNav(show: Boolean) {
        showBottomNavEvent.trySend(show)
    }

    private val selectionModeActiveFlow = kotlinx.coroutines.flow.MutableStateFlow(false)

    fun setSelectionModeActive(active: Boolean) {
        selectionModeActiveFlow.value = active
    }

    sealed interface Tab {
        data class Library(val mangaIdToOpen: Long? = null) : Tab
        data object Updates : Tab
        data object History : Tab
        data class Browse(val toExtensions: Boolean = false) : Tab
        data class More(val toDownloads: Boolean) : Tab
    }
}
