package eu.kanade.tachiyomi.ui.home

import androidx.activity.compose.BackHandler
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.expandVertically
import androidx.compose.animation.shrinkVertically
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBarDefaults
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.fastForEach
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
import eu.kanade.presentation.theme.background.LocalNoxBackgroundActive
import eu.kanade.presentation.theme.background.NoxAppBackground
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
        val backgroundStyle by uiPreferences.appBackgroundStyle.collectAsState()
        val isBackgroundActive = backgroundStyle != AppBackgroundStyle.NONE
        val activeTabs = if (layoutStyle == AppLayoutStyle.YOKAI) YOKAI_TABS else TABS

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
                    Injekt.get<DiscordRichPresenceManager>()
                        .updateAppNavigationPresence(appScreen, isIncognito = incognitoMode)
                }
            }
            LaunchedEffect(layoutStyle) {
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
                    Scaffold(
                        containerColor = Color.Transparent,
                        startBar = {
                            if (isTabletUi()) {
                                NavigationRail {
                                    activeTabs.fastForEach {
                                        NavigationRailItem(it)
                                    }
                                }
                            }
                        },
                        bottomBar = {
                            val globalProgress by GlobalProgressBus.state.collectAsState()
                            Column(modifier = Modifier.fillMaxWidth()) {
                                globalProgress?.let { progress ->
                                    Box(
                                        modifier = if (isTabletUi()) {
                                            Modifier.windowInsetsPadding(NavigationBarDefaults.windowInsets)
                                        } else {
                                            Modifier
                                        },
                                    ) {
                                        GlobalProgressBanner(state = progress)
                                    }
                                }
                                if (!isTabletUi()) {
                                    val bottomNavVisible by produceState(initialValue = true) {
                                        showBottomNavEvent.receiveAsFlow().collectLatest { value = it }
                                    }
                                    AnimatedVisibility(
                                        visible = bottomNavVisible,
                                        enter = expandVertically(),
                                        exit = shrinkVertically(),
                                    ) {
                                        HomeBottomBar(
                                            layoutStyle = layoutStyle,
                                            tabs = activeTabs,
                                        )
                                    }
                                }
                            }
                        },
                        contentWindowInsets = WindowInsets(0),
                    ) { contentPadding ->
                        // Phone: the floating bottom bar sits over the bottom of the content, so reserve its
                        // height here. The consumed inset would otherwise let the last list rows slide under it.
                        val homeBottomInset = HomeChromeLayout.contentBottomInset(
                            isTablet = isTabletUi(),
                            barBottomPadding = contentPadding.calculateBottomPadding(),
                        )
                        // The space is already reserved above, so snackbars must not add it again.
                        CompositionLocalProvider(
                            eu.kanade.presentation.layout.LocalHomeBottomBarPadding provides 0.dp,
                        ) {
                            Box(
                                modifier = Modifier
                                    .padding(
                                        // The tablet rail lives in the Scaffold's startBar slot; offset the
                                        // content by its width or the rail draws over the screen.
                                        start = contentPadding.calculateStartPadding(LocalLayoutDirection.current),
                                        top = contentPadding.calculateTopPadding(),
                                        bottom = homeBottomInset,
                                    )
                                    .consumeWindowInsets(contentPadding),
                            ) {
                                val tabScopeKey = rememberSaveable { UUID.randomUUID().toString() }
                                AnimatedContent(
                                    targetState = tabNavigator.current,
                                    transitionSpec = {
                                        materialFadeThroughIn(
                                            initialScale = 1f,
                                            durationMillis = TabFadeDuration,
                                        ) togetherWith
                                            materialFadeThroughOut(durationMillis = TabFadeDuration)
                                    },
                                    label = "tabContent",
                                    contentKey = { it.key },
                                ) {
                                    tabNavigator.saveableState(key = "currentTab:$tabScopeKey", it) {
                                        it.Content()
                                    }
                                }
                            }
                        }
                    }

                    if (showYokaiOverflow) {
                        YokaiOverflowDialog(
                            downloadedOnly = downloadedOnly,
                            onDownloadedOnlyChange = { basePreferences.downloadedOnly.set(it) },
                            incognitoMode = incognitoMode,
                            onIncognitoModeChange = { basePreferences.incognitoMode.set(it) },
                            onClickDownloadQueue = { navigator.push(DownloadQueueScreen) },
                            onClickCategories = { navigator.push(CategoryScreen()) },
                            onClickStats = { navigator.push(StatsScreen()) },
                            onClickDataAndStorage = {
                                navigator.push(SettingsScreen(SettingsScreen.Destination.DataAndStorage))
                            },
                            onClickSettings = { navigator.push(SettingsScreen()) },
                            onClickAbout = { navigator.push(SettingsScreen(SettingsScreen.Destination.About)) },
                            onDismissRequest = { showYokaiOverflow = false },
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
    private fun HomeBottomBar(
        layoutStyle: AppLayoutStyle,
        tabs: List<eu.kanade.presentation.util.Tab>,
    ) {
        when (layoutStyle) {
            AppLayoutStyle.NOX -> {
                // Preserved official Nox floating pill bottom bar
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .windowInsetsPadding(NavigationBarDefaults.windowInsets)
                        .padding(start = 16.dp, end = 16.dp, bottom = 10.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .shadow(
                                elevation = 16.dp,
                                shape = RoundedCornerShape(32.dp),
                                spotColor = Color.Black.copy(alpha = 0.65f),
                            )
                            .border(
                                width = 1.dp,
                                color = MaterialTheme.colorScheme.primary.copy(alpha = 0.35f),
                                shape = RoundedCornerShape(32.dp),
                            ),
                        shape = RoundedCornerShape(32.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.94f),
                        tonalElevation = 8.dp,
                    ) {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(68.dp)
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
                        .windowInsetsPadding(NavigationBarDefaults.windowInsets)
                        .padding(start = 14.dp, end = 14.dp, bottom = 8.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .shadow(
                                elevation = 12.dp,
                                shape = RoundedCornerShape(24.dp),
                                spotColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.25f),
                            ),
                        shape = RoundedCornerShape(24.dp),
                        color = MaterialTheme.colorScheme.surfaceContainerHigh.copy(alpha = 0.88f),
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
                                .height(66.dp)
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
        NavigationBarItem(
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
                    style = labelStyle,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
            alwaysShowLabel = alwaysShowLabel,
        )
    }

    @Composable
    fun NavigationRailItem(tab: eu.kanade.presentation.util.Tab) {
        val tabNavigator = LocalTabNavigator.current
        val navigator = LocalNavigator.currentOrThrow
        val scope = rememberCoroutineScope()
        val selected = tabNavigator.current::class == tab::class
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
                    style = MaterialTheme.typography.labelLarge,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            },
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
                            Badge {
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
                            Badge {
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

    sealed interface Tab {
        data class Library(val mangaIdToOpen: Long? = null) : Tab
        data object Updates : Tab
        data object History : Tab
        data class Browse(val toExtensions: Boolean = false) : Tab
        data class More(val toDownloads: Boolean) : Tab
    }
}
