package eu.kanade.tachiyomi.r26

import eu.kanade.domain.source.interactor.GetSourcesWithFavoriteCount
import eu.kanade.domain.source.interactor.SetMigrateSorting
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.ui.browse.migration.search.shouldPopPreviousMangaScreen
import eu.kanade.tachiyomi.ui.browse.migration.sources.MigrateSourceViewModel
import eu.kanade.tachiyomi.ui.browse.migration.sources.filterMigrateSourcesByMedia
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.domain.source.model.Source
import java.io.File

@OptIn(ExperimentalCoroutinesApi::class)
class R26_2MigrationRegressionTest {

    private val testDispatcher = StandardTestDispatcher()

    @BeforeEach
    fun setUp() {
        Dispatchers.setMain(testDispatcher)
    }

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    private fun resolveAppFile(rel: String): File {
        val candidates = listOf(File(rel), File("app/$rel"))
        return candidates.firstOrNull { it.exists() }
            ?: error("Could not locate $rel from cwd=${File(".").absolutePath}")
    }

    private fun makeSource(id: Long, isAnime: Boolean = false, isNovel: Boolean = false): Source {
        return Source(
            id = id,
            lang = "pt-BR",
            name = "Source-$id",
            supportsLatest = true,
            isStub = false,
            isAnime = isAnime,
            isNovel = isNovel,
        )
    }

    @Test
    fun filterMigrateSourcesByMediaIsolatesStreamingAndAllModalities() {
        val manga = makeSource(1L) to 5L
        val anime = makeSource(2L, isAnime = true) to 3L
        val novel = makeSource(3L, isNovel = true) to 2L
        val all = listOf(manga, anime, novel)

        assertEquals(listOf(manga), filterMigrateSourcesByMedia(all, "Manga"))
        assertEquals(listOf(anime), filterMigrateSourcesByMedia(all, "Anime"))
        assertEquals(listOf(novel), filterMigrateSourcesByMedia(all, "Novel"))
        assertTrue(
            filterMigrateSourcesByMedia(all, "Streaming").isEmpty(),
            "Streaming must never fall through to manga sources",
        )
    }

    @Test
    fun migrateSourceViewModelStopsLoadingAndEmitsEventOnError() = runBlocking {
        val dirFlow = MutableStateFlow(SetMigrateSorting.Direction.ASCENDING)
        val modeFlow = MutableStateFlow(SetMigrateSorting.Mode.ALPHABETICAL)
        val dirPref = mockk<Preference<SetMigrateSorting.Direction>> {
            every { changes() } returns dirFlow
            every { get() } returns SetMigrateSorting.Direction.ASCENDING
        }
        val modePref = mockk<Preference<SetMigrateSorting.Mode>> {
            every { changes() } returns modeFlow
            every { get() } returns SetMigrateSorting.Mode.ALPHABETICAL
        }
        val prefs = mockk<SourcePreferences> {
            every { migrationSortingDirection } returns dirPref
            every { migrationSortingMode } returns modePref
        }
        val getSources = mockk<GetSourcesWithFavoriteCount> {
            every { subscribe() } returns flow { throw IllegalStateException("boom") }
        }
        val setSorting = mockk<SetMigrateSorting>(relaxed = true)

        val vm = MigrateSourceViewModel(
            preferences = prefs,
            getSourcesWithFavoriteCount = getSources,
            setMigrateSorting = setSorting,
        )

        val event = withTimeout(5_000) { vm.channel.first() }
        assertEquals(MigrateSourceViewModel.Event.FailedFetchingSourcesWithCount, event)
        assertFalse(vm.state.value.isLoading, "isLoading must clear when source fetch fails")
    }

    @Test
    fun shouldPopPreviousMangaScreenHandlesStackShapes() {
        val manga = MangaScreen(42L)
        assertTrue(shouldPopPreviousMangaScreen(listOf("home", manga, "migrateSearch")))
        assertFalse(shouldPopPreviousMangaScreen(listOf("home", "migrateManga", "migrateSearch")))
        assertFalse(shouldPopPreviousMangaScreen(listOf("migrateSearch")))
        assertFalse(shouldPopPreviousMangaScreen(emptyList()))
    }

    @Test
    fun migrationScreensPreservePcR2501SafetyGuards() {
        val tab = resolveAppFile("src/main/java/eu/kanade/tachiyomi/ui/browse/migration/sources/MigrateSourceTab.kt").readText()
        assertTrue(tab.contains("viewModel.channel.collectLatest"))
        assertTrue(tab.contains("\"Streaming\" -> false"))

        val search = resolveAppFile("src/main/java/eu/kanade/tachiyomi/ui/browse/migration/search/MigrateSearchScreen.kt").readText()
        assertFalse(search.contains("state.from!!"))
        assertFalse(search.contains("popUntil { navigator.items.contains"))
        assertTrue(search.contains("shouldPopPreviousMangaScreen(navigator.items)"))

        val manga = resolveAppFile("src/main/java/eu/kanade/tachiyomi/ui/browse/migration/manga/MigrateMangaScreen.kt").readText()
        assertFalse(manga.contains("state.source!!.name"))
        assertTrue(manga.contains("key = { it.id }"))
        assertTrue(manga.contains("88.dp"))

        val srcSearch = resolveAppFile("src/main/java/eu/kanade/tachiyomi/ui/browse/migration/search/MigrateSourceSearchScreen.kt").readText()
        assertTrue(srcSearch.contains("MangaScreen(dialog.target.id, true)"))
    }
}
