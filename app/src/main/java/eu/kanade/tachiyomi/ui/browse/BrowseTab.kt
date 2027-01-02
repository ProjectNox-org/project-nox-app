package eu.kanade.tachiyomi.ui.browse

import androidx.compose.animation.graphics.res.animatedVectorResource
import androidx.compose.animation.graphics.res.rememberAnimatedVectorPainter
import androidx.compose.animation.graphics.vector.AnimatedImageVector
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Category
import androidx.compose.material.icons.outlined.LibraryBooks
import androidx.compose.material.icons.outlined.MenuBook
import androidx.compose.material.icons.outlined.Tv
import androidx.compose.material3.ListItem
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.tab.LocalTabNavigator
import cafe.adriel.voyager.navigator.tab.TabOptions
import eu.kanade.presentation.components.AppBar
import eu.kanade.presentation.components.TabbedScreen
import eu.kanade.presentation.components.TopMediaSelector
import eu.kanade.presentation.util.Tab
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.ui.browse.anime.AnimeExtensionsViewModel
import eu.kanade.tachiyomi.ui.browse.anime.animeExtensionsTab
import eu.kanade.tachiyomi.ui.browse.anime.animeSourcesTab
import eu.kanade.tachiyomi.ui.browse.extension.ExtensionsViewModel
import eu.kanade.tachiyomi.ui.browse.extension.extensionsTab
import eu.kanade.tachiyomi.ui.browse.feed.feedTab
import eu.kanade.tachiyomi.ui.browse.migration.sources.migrateSourceTab
import eu.kanade.tachiyomi.ui.browse.novel.novelSourcesTab
import eu.kanade.tachiyomi.ui.browse.novel.novelsTab
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalAnimeSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalNovelSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.browse.source.sourcesTab
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.main.MainActivity
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch
import tachiyomi.i18n.MR
import tachiyomi.i18n.browse
import tachiyomi.i18n.browse_all_label
import tachiyomi.i18n.browse_media_anime
import tachiyomi.i18n.browse_media_manga
import tachiyomi.i18n.browse_media_novel
import tachiyomi.i18n.browse_media_streaming
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

data object BrowseTab : Tab {

    override val options: TabOptions
        @Composable
        get() {
            val isSelected = LocalTabNavigator.current.current.key == key
            val image = AnimatedImageVector.animatedVectorResource(R.drawable.anim_browse_enter)
            return TabOptions(
                index = 3u,
                title = stringResource(MR.strings.browse),
                icon = rememberAnimatedVectorPainter(image, isSelected),
            )
        }

    override suspend fun onReselect(navigator: Navigator) {
        val uiPreferences = Injekt.get<eu.kanade.domain.ui.UiPreferences>()
        val visibility = eu.kanade.domain.ui.MediaVisibility.fromHiddenFlags(
            hideMangas = uiPreferences.hideMangas.get(),
            hideAnimes = uiPreferences.hideAnimes.get(),
            hideNovels = uiPreferences.hideNovels.get(),
            hideStreaming = uiPreferences.hideStreaming.get(),
        )
        val lastMedia = visibility.coerceMediaKey(uiPreferences.lastUsedBrowseMedia.get())
        when (lastMedia) {
            "Anime" -> navigator.push(GlobalAnimeSearchScreen())
            "Novel" -> navigator.push(GlobalNovelSearchScreen())
            "Streaming" -> navigator.push(eu.kanade.tachiyomi.ui.browse.external.GlobalStreamingSearchScreen())
            else -> navigator.push(GlobalSearchScreen())
        }
    }

    private val switchToExtensionTabChannel = Channel<Unit>(1, BufferOverflow.DROP_OLDEST)

    fun showExtension() {
        switchToExtensionTabChannel.trySend(Unit)
    }

    @Composable
    override fun Content() {
        val uiPreferences = androidx.compose.runtime.remember { Injekt.get<eu.kanade.domain.ui.UiPreferences>() }
        val hideMangas by uiPreferences.hideMangas.collectAsState()
        val hideAnimes by uiPreferences.hideAnimes.collectAsState()
        val hideNovels by uiPreferences.hideNovels.collectAsState()
        val hideStreaming by uiPreferences.hideStreaming.collectAsState()
        val hideFeedTab by uiPreferences.hideFeedTab.collectAsState()
        val visibleMediaList = remember(hideMangas, hideAnimes, hideNovels, hideStreaming) {
            buildList {
                if (!hideMangas) add("Manga")
                if (!hideAnimes) add("Anime")
                if (!hideNovels) add("Novel")
                if (!hideStreaming) add("Streaming")
            }.ifEmpty { listOf("Manga") }
        }
        val rawSelectedMedia by uiPreferences.lastUsedBrowseMedia.collectAsState()
        val selectedMedia = if (rawSelectedMedia in visibleMediaList) rawSelectedMedia else visibleMediaList.first()
        LaunchedEffect(visibleMediaList, rawSelectedMedia) {
            if (rawSelectedMedia !in visibleMediaList) {
                uiPreferences.lastUsedBrowseMedia.set(visibleMediaList.first())
            }
        }

        val context = LocalContext.current
        val isTabActive = LocalTabNavigator.current.current.key == key

        // Lazily create only the ViewModels for the currently selected media so opening Browse
        // never triggers 7 ViewModel/DB subscriptions simultaneously on the main thread.
        val isStreaming = selectedMedia == "Streaming"
        val sourcesViewModel = if (selectedMedia == "Manga" || selectedMedia == "All") {
            viewModel<eu.kanade.tachiyomi.ui.browse.source.SourcesViewModel>()
        } else {
            null
        }
        val animeSourcesViewModel = if (selectedMedia == "Anime") {
            viewModel<eu.kanade.tachiyomi.ui.browse.anime.AnimeSourcesViewModel>()
        } else {
            null
        }
        val novelSourcesViewModel = if (selectedMedia == "Novel") {
            viewModel<eu.kanade.tachiyomi.ui.browse.novel.NovelSourcesViewModel>()
        } else {
            null
        }

        val extensionsViewModel = if (selectedMedia == "Manga" || selectedMedia == "All") {
            viewModel<ExtensionsViewModel>()
        } else {
            null
        }
        val animeExtensionsViewModel = if (selectedMedia == "Anime") {
            viewModel<AnimeExtensionsViewModel>()
        } else {
            null
        }

        val novelsViewModel = if (selectedMedia == "Novel") {
            viewModel<eu.kanade.tachiyomi.ui.browse.novel.NovelsViewModel>()
        } else {
            null
        }
        val feedViewModel = if (!hideFeedTab && !isStreaming) {
            viewModel<eu.kanade.tachiyomi.ui.browse.feed.FeedViewModel>()
        } else {
            null
        }
        val feedSearchQuery = if (feedViewModel != null) {
            feedViewModel.searchQuery.collectAsState().value
        } else {
            null
        }

        val scope = rememberCoroutineScope()
        val tabsCount = if (hideFeedTab) 3 else 4
        val addonsPageIndex = if (isStreaming) 1 else -1
        val feedPageIndex = if (hideFeedTab) -1 else 3
        val lastPageByMedia = remember { mutableMapOf<String, Int>() }
        val state = rememberPagerState(initialPage = (lastPageByMedia[selectedMedia] ?: 0).coerceIn(0, tabsCount - 1)) { tabsCount }
        LaunchedEffect(selectedMedia, hideFeedTab, tabsCount) {
            val saved = (lastPageByMedia[selectedMedia] ?: 0).coerceIn(0, tabsCount - 1)
            if (state.currentPage != saved) {
                state.scrollToPage(saved)
            }
        }
        LaunchedEffect(selectedMedia, state.currentPage, tabsCount) {
            if (state.currentPage in 0 until tabsCount) {
                lastPageByMedia[selectedMedia] = state.currentPage
            }
        }

        val tabs = if (isStreaming) {
            buildList {
                add(
                    eu.kanade.tachiyomi.ui.browse.external.streamingSourcesTab(
                        onOpenAddonsStore = {
                            scope.launch { state.animateScrollToPage(addonsPageIndex) }
                        },
                    ),
                )
                add(eu.kanade.tachiyomi.ui.browse.external.addonsStoreTab())
                add(
                    eu.kanade.tachiyomi.ui.browse.external.streamingMigrateTab(
                        onOpenAddonsStore = {
                            scope.launch { state.animateScrollToPage(addonsPageIndex) }
                        },
                    ),
                )
                if (!hideFeedTab) {
                    add(
                        eu.kanade.tachiyomi.ui.browse.external.streamingFeedTab(
                            onOpenAddonsStore = {
                                scope.launch { state.animateScrollToPage(addonsPageIndex) }
                            },
                        ),
                    )
                }
            }
        } else {
            val activeSourcesTab = when (selectedMedia) {
                "Anime" -> animeSourcesTab(animeSourcesViewModel!!)
                "Novel" -> novelSourcesTab(novelSourcesViewModel!!)
                else -> sourcesTab(sourcesViewModel!!)
            }
            val activeExtensionsTab = when (selectedMedia) {
                "Anime" -> animeExtensionsTab(animeExtensionsViewModel!!)
                "Novel" -> novelsTab(novelsViewModel!!)
                else -> extensionsTab(extensionsViewModel!!)
            }
            buildList {
                add(activeSourcesTab)
                add(activeExtensionsTab)
                add(migrateSourceTab(selectedMedia))
                if (!hideFeedTab && feedViewModel != null) {
                    add(feedTab(selectedMedia, isActive = isTabActive && state.currentPage == feedPageIndex, feedViewModel = feedViewModel))
                }
            }
        }

        var isTopContentVisible by rememberSaveable { mutableStateOf(true) }

        LaunchedEffect(isTabActive, state.currentPage, selectedMedia) {
            if (!isTabActive) return@LaunchedEffect
            isTopContentVisible = true
            if (state.currentPage == 1) {
                when (selectedMedia) {
                    "Anime" -> animeExtensionsViewModel?.ensureCatalogLoaded()
                    "Manga" -> extensionsViewModel?.ensureCatalogLoaded()
                }
            }
            val browseScreen = when (state.currentPage) {
                0 -> eu.kanade.tachiyomi.data.discord.DiscordAppScreen.BROWSE_SOURCES
                1 -> when (selectedMedia) {
                    "Anime" -> eu.kanade.tachiyomi.data.discord.DiscordAppScreen.BROWSE_ANIME_EXTENSIONS
                    "Novel" -> eu.kanade.tachiyomi.data.discord.DiscordAppScreen.BROWSE_NOVEL_EXTENSIONS
                    else -> eu.kanade.tachiyomi.data.discord.DiscordAppScreen.BROWSE_MANGA_EXTENSIONS
                }
                feedPageIndex -> eu.kanade.tachiyomi.data.discord.DiscordAppScreen.FEED
                else -> eu.kanade.tachiyomi.data.discord.DiscordAppScreen.BROWSE
            }
            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Default) {
                val isIncognito = Injekt.get<eu.kanade.domain.base.BasePreferences>().incognitoMode.get()
                eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager
                    .updateAppNavigationIfEnabled(browseScreen, isIncognito = isIncognito)
            }
        }

        val homeBottomBarScroll = eu.kanade.presentation.layout.LocalHomeBottomBarScrollConnection.current
        val nestedScrollConnection = remember(homeBottomBarScroll) {
            var scrollAccum = 0f
            object : NestedScrollConnection {
                override fun onPreScroll(available: Offset, source: NestedScrollSource): Offset {
                    val delta = available.y
                    if (delta != 0f) {
                        scrollAccum = if ((scrollAccum > 0f && delta < 0f) || (scrollAccum < 0f && delta > 0f)) {
                            delta
                        } else {
                            scrollAccum + delta
                        }
                        if (scrollAccum <= -48f) {
                            if (isTopContentVisible) isTopContentVisible = false
                            scrollAccum = 0f
                        } else if (scrollAccum >= 48f) {
                            if (!isTopContentVisible) isTopContentVisible = true
                            scrollAccum = 0f
                        }
                    }
                    homeBottomBarScroll?.onPreScroll(available, source)
                    return Offset.Zero
                }

                override fun onPostScroll(
                    consumed: Offset,
                    available: Offset,
                    source: NestedScrollSource,
                ): Offset {
                    homeBottomBarScroll?.onPostScroll(consumed, available, source)
                    return Offset.Zero
                }
            }
        }

        DisposableEffect(Unit) {
            onDispose {
                HomeScreen.showBottomNav(true)
            }
        }

        TabbedScreen(
            title = when (selectedMedia) {
                "All" -> stringResource(MR.strings.browse_all_label)
                "Anime" -> stringResource(MR.strings.browse_media_anime)
                "Novel" -> stringResource(MR.strings.browse_media_novel)
                "Streaming" -> stringResource(MR.strings.browse_media_streaming)
                else -> stringResource(MR.strings.browse_media_manga)
            },
            tabs = tabs,
            state = state,
            searchQuery = when {
                // Sources (page 0) and Extensions (page 1) manage their own single inline SourcesSearchBox
                // below the tabs so typing never mirrors or opens the top bar search.
                !hideFeedTab && state.currentPage == feedPageIndex -> feedSearchQuery
                else -> null
            },
            onChangeSearchQuery = { query ->
                if (!hideFeedTab && state.currentPage == feedPageIndex) {
                    feedViewModel?.search(query)
                }
            },
            topContent = {
                TopMediaSelector(
                    selectedMedia = selectedMedia,
                    onSelectMedia = { uiPreferences.lastUsedBrowseMedia.set(it) },
                    showAll = false,
                    showMangas = !hideMangas,
                    showAnimes = !hideAnimes,
                    showNovels = !hideNovels,
                    showStreaming = !hideStreaming,
                )
            },
            nestedScrollConnection = nestedScrollConnection,
            isTopContentVisible = isTopContentVisible,
        )

        LaunchedEffect(Unit) {
            switchToExtensionTabChannel.receiveAsFlow()
                .collectLatest { state.scrollToPage(1) }
        }

        LaunchedEffect(Unit) {
            (context as? MainActivity)?.ready = true
        }
    }
}
