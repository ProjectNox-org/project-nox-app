package eu.kanade.tachiyomi.ui.browse.feed

import eu.kanade.domain.feed.FeedPreferences
import eu.kanade.domain.feed.FeedSection
import eu.kanade.domain.feed.FeedSectionKind
import eu.kanade.domain.source.interactor.GetEnabledAnimeSources
import eu.kanade.domain.source.interactor.GetEnabledNovelSources
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.tachiyomi.extension.novel.NovelExtensionManager
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.service.SourceManager

@OptIn(ExperimentalCoroutinesApi::class)
class FeedViewModelTest {

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun createViewModel(
        feedPrefs: FeedPreferences,
        enabledSources: List<Source> = emptyList(),
        sourceMap: Map<Long, CatalogueSource> = emptyMap(),
        sourceTimeoutMs: Long = 300L,
        batchTimeoutMs: Long = 1_000L,
    ): FeedViewModel {
        val getEnabledSources = mockk<GetEnabledSources> {
            every { subscribe() } returns flowOf(enabledSources)
        }
        val getEnabledAnimeSources = mockk<GetEnabledAnimeSources> {
            every { subscribe() } returns flowOf(emptyList())
        }
        val getEnabledNovelSources = mockk<GetEnabledNovelSources> {
            every { subscribe() } returns flowOf(emptyList())
        }
        val getLibraryManga = mockk<GetLibraryManga> {
            coEvery { await() } returns emptyList()
        }
        val novelExtManager = mockk<NovelExtensionManager> {
            every { installedExtensions } returns MutableStateFlow(emptyList())
        }
        val sourceManager = mockk<SourceManager> {
            every { get(ofType<Long>()) } answers { sourceMap[firstArg<Long>()] }
        }
        val networkToLocalManga = mockk<NetworkToLocalManga> {
            coEvery { this@mockk.invoke(ofType<List<Manga>>()) } answers {
                val list = firstArg<List<Manga>>()
                list.mapIndexed { idx, m -> m.copy(id = idx.toLong() + 1L) }
            }
        }
        return FeedViewModel(
            getEnabledSources = getEnabledSources,
            getLibraryManga = getLibraryManga,
            getEnabledAnimeSources = getEnabledAnimeSources,
            getEnabledNovelSources = getEnabledNovelSources,
            novelExtensionManager = novelExtManager,
            sourceManager = sourceManager,
            networkToLocalManga = networkToLocalManga,
            feedPreferences = feedPrefs,
            ioDispatcher = Dispatchers.Default,
            sourceTimeoutMs = sourceTimeoutMs,
            batchTimeoutMs = batchTimeoutMs,
        )
    }

    @Test
    fun `configured feed with uninstalled restored sources finishes cleanly instead of infinite loading`() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        val feedPrefs = FeedPreferences(InMemoryPreferenceStore())
        feedPrefs.save(
            listOf(
                FeedSection("missing-1", sourceId = 9991L, sourceName = "Ghost 1", media = "Manga", kind = FeedSectionKind.LATEST),
                FeedSection("missing-2", sourceId = 9992L, sourceName = "Ghost 2", media = "Manga", kind = FeedSectionKind.POPULAR),
            ),
        )
        val vm = createViewModel(feedPrefs = feedPrefs)
        vm.load("Manga")

        val terminal = withTimeout(5_000L) {
            vm.state.first { it is FeedViewModel.State.Success && !it.isRefreshing } as FeedViewModel.State.Success
        }
        assertTrue(terminal.isConfigured)
        assertTrue(terminal.rows.isEmpty())
        assertEquals(2, terminal.failedSources)
        assertFalse(terminal.isRefreshing)
    }

    @Test
    fun `hanging first configured source does not block fast second source or leave loading stuck`() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        val feedPrefs = FeedPreferences(InMemoryPreferenceStore())
        feedPrefs.save(
            listOf(
                FeedSection("slow", sourceId = 1L, sourceName = "Slow Source", media = "Manga", kind = FeedSectionKind.LATEST),
                FeedSection("fast", sourceId = 2L, sourceName = "Fast Source", media = "Manga", kind = FeedSectionKind.LATEST),
            ),
        )
        val slowSource = fakeCatalogueSource(1L, "Slow Source") {
            delay(10_000L)
            MangasPage(emptyList(), false)
        }
        val fastSource = fakeCatalogueSource(2L, "Fast Source") {
            MangasPage(
                listOf(SManga.create().apply { url = "/ok"; title = "Fast Manga" }),
                false,
            )
        }
        val vm = createViewModel(
            feedPrefs = feedPrefs,
            sourceMap = mapOf(1L to slowSource, 2L to fastSource),
            sourceTimeoutMs = 200L,
            batchTimeoutMs = 800L,
        )
        vm.load("Manga")

        val fastVisible = withTimeout(2_000L) {
            vm.state.first { it is FeedViewModel.State.Success && it.rows.isNotEmpty() } as FeedViewModel.State.Success
        }
        assertEquals("Fast Source", fastVisible.rows.single().sourceName)

        val finalState = withTimeout(3_000L) {
            vm.state.first { it is FeedViewModel.State.Success && it.failedSources == 1 } as FeedViewModel.State.Success
        }
        assertEquals(1, finalState.rows.size)
        assertEquals(1, finalState.failedSources)
    }

    @Test
    fun `unconfigured feed with zero enabled sources resolves immediately to empty Success`() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        val vm = createViewModel(feedPrefs = FeedPreferences(InMemoryPreferenceStore()))
        vm.load("Manga")

        val terminal = withTimeout(3_000L) {
            vm.state.first { it is FeedViewModel.State.Success } as FeedViewModel.State.Success
        }
        assertFalse(terminal.isConfigured)
        assertTrue(terminal.rows.isEmpty())
    }

    private fun fakeCatalogueSource(
        id: Long,
        name: String,
        onFetch: suspend () -> MangasPage,
    ): CatalogueSource = object : CatalogueSource {
        override val id: Long = id
        override val name: String = name
        override val lang: String = "pt-BR"
        override val supportsLatest: Boolean = true
        override suspend fun getPopularManga(page: Int): MangasPage = onFetch()
        override suspend fun getLatestUpdates(page: Int): MangasPage = onFetch()
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage = onFetch()
        override fun getFilterList(): FilterList = FilterList()
        override suspend fun getMangaUpdate(manga: SManga, chapters: List<SChapter>, fetchDetails: Boolean, fetchChapters: Boolean): SMangaUpdate =
            throw UnsupportedOperationException()
        override suspend fun getPageList(chapter: SChapter): List<Page> = emptyList()
        @Deprecated("Deprecated")
        override fun fetchPopularManga(page: Int) = throw UnsupportedOperationException()
        @Deprecated("Deprecated")
        override fun fetchLatestUpdates(page: Int) = throw UnsupportedOperationException()
        @Deprecated("Deprecated")
        override fun fetchSearchManga(page: Int, query: String, filters: FilterList) = throw UnsupportedOperationException()
        @Deprecated("Deprecated")
        override fun fetchMangaDetails(manga: SManga) = throw UnsupportedOperationException()
        @Deprecated("Deprecated")
        override fun fetchChapterList(manga: SManga) = throw UnsupportedOperationException()
        @Deprecated("Deprecated")
        override fun fetchPageList(chapter: SChapter) = throw UnsupportedOperationException()
    }
}
