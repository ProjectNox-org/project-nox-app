package eu.kanade.domain.feed

import eu.kanade.domain.source.interactor.GetEnabledAnimeSources
import eu.kanade.domain.source.interactor.GetEnabledNovelSources
import eu.kanade.domain.source.interactor.GetEnabledSources
import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.data.backup.restore.restorers.BackupPreferenceSanitizer
import eu.kanade.tachiyomi.extension.novel.NovelExtensionManager
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.ui.browse.feed.FeedViewModel
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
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
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager

private class FakeTextFilter(name: String, state: String = "") : Filter.Text(name, state)
private class FakeCheckFilter(name: String, state: Boolean = false) : Filter.CheckBox(name, state)
private class FakeTriFilter(name: String, state: Int = STATE_IGNORE) : Filter.TriState(name, state)
private class FakeSelectFilter(name: String, values: Array<String>, state: Int = 0) :
    Filter.Select<String>(name, values, state)
private class FakeSortFilter(name: String, values: Array<String>, state: Selection? = null) :
    Filter.Sort(name, values, state)
private class FakeGroupFilter(name: String, state: List<Filter<*>>) : Filter.Group<Filter<*>>(name, state)

private class FakeAnimeSelect(name: String, values: Array<String>, state: Int = 0) :
    AnimeFilter.Select<String>(name, values, state)
private class FakeAnimeCheck(name: String, state: Boolean = false) :
    AnimeFilter.CheckBox(name, state)

@OptIn(ExperimentalCoroutinesApi::class)
class SavedFilterAndFeedIntegrationTest {

    @AfterEach
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `portraitColumns defaults to 2 works per row while respecting explicit preference`() {
        val store = InMemoryPreferenceStore()
        val prefs = LibraryPreferences(store)
        assertEquals(2, prefs.portraitColumns.defaultValue())
        assertEquals(2, prefs.portraitColumns.get())

        prefs.portraitColumns.set(4)
        assertEquals(4, prefs.portraitColumns.get())
    }

    @Test
    fun `SourceFilterSerializer round-trips manga filters and degrades safely on extension changes`() {
        val modified = FilterList(
            listOf(
                FakeTextFilter("Autor", "Oda"),
                FakeSelectFilter("Áudio", arrayOf("Todos", "Dublado", "Legendado"), state = 1),
                FakeSortFilter("Ordenar", arrayOf("Popular", "A-Z"), Filter.Sort.Selection(1, true)),
                FakeGroupFilter(
                    "Gêneros",
                    listOf(
                        FakeCheckFilter("Ação", true),
                        FakeTriFilter("Isekai", Filter.TriState.STATE_EXCLUDE),
                        FakeCheckFilter("FiltroAntigo", true),
                    ),
                ),
            ),
        )
        val json = SourceFilterSerializer.serialize(modified)
        assertTrue(json.isNotBlank())
        assertTrue(SourceFilterSerializer.summarize(json).contains("Dublado"))

        // Target after extension update: FiltroAntigo removed, Áudio reordered/trimmed, Ordenar trimmed
        val updatedTarget = FilterList(
            listOf(
                FakeSelectFilter("Áudio", arrayOf("Todos", "Dublado"), state = 0),
                FakeTextFilter("Autor", ""),
                FakeSortFilter("Ordenar", arrayOf("Popular"), null),
                FakeGroupFilter(
                    "Gêneros",
                    listOf(
                        FakeTriFilter("Isekai", Filter.TriState.STATE_IGNORE),
                        FakeCheckFilter("Ação", false),
                    ),
                ),
            ),
        )
        val report = SourceFilterSerializer.applyTo(updatedTarget, json)
        assertEquals(5, report.appliedCount)
        assertEquals(listOf("FiltroAntigo"), report.missingFilters)
        assertEquals(listOf("Ordenar"), report.clampedFilters)

        val appliedAudio = updatedTarget[0] as Filter.Select<*>
        val appliedAutor = updatedTarget[1] as Filter.Text
        val appliedSort = updatedTarget[2] as Filter.Sort
        val appliedGroup = updatedTarget[3] as Filter.Group<*>
        assertEquals(1, appliedAudio.state)
        assertEquals("Oda", appliedAutor.state)
        assertEquals(0, appliedSort.state?.index)
        assertEquals(Filter.TriState.STATE_EXCLUDE, (appliedGroup.state[0] as Filter.TriState).state)
        assertTrue((appliedGroup.state[1] as Filter.CheckBox).state)
    }

    @Test
    fun `SavedSearchPreferences supports filter-only presets, rename, persistence, and backup sanitizer`() {
        val store = PersistentInMemoryStore()
        val savedPrefs = SavedSearchPreferences(store)
        val feedPrefs = FeedPreferences(store)

        val animeFilters = AnimeFilterList(
            listOf(
                FakeAnimeSelect("Idioma", arrayOf("Todos", "Dublado", "Legendado"), state = 1),
                FakeAnimeCheck("HD", state = true),
            ),
        )
        val serialized = SourceFilterSerializer.serialize(animeFilters)
        val created = savedPrefs.add(
            sourceId = 555L,
            name = "Animes Dublados",
            query = "",
            filtersJson = serialized,
        )
        assertEquals("", created.query)
        assertEquals("Animes Dublados", created.name)
        assertTrue(created.filtersJson.isNotBlank())

        savedPrefs.update(created.id, name = "Somente Dublados HD")
        val reloaded = SavedSearchPreferences(store).getById(created.id)
        assertNotNull(reloaded)
        assertEquals("Somente Dublados HD", reloaded!!.name)

        feedPrefs.add(
            FeedSection(
                id = "feed-dub",
                sourceId = 555L,
                sourceName = "AnimeSource",
                media = "Anime",
                kind = FeedSectionKind.SAVED_SEARCH,
                query = "",
                savedSearchId = reloaded.id,
                savedSearchName = reloaded.name,
                filtersJson = reloaded.filtersJson,
            ),
        )

        val sanitizerSaved = BackupPreferenceSanitizer.evaluate(
            key = "pref_saved_searches",
            value = savedPrefs.raw.get(),
            origin = BackupPreferenceSanitizer.Origin.PROJECT_NOX,
            existingLocalValue = "",
        )
        val sanitizerFeed = BackupPreferenceSanitizer.evaluate(
            key = "pref_feed_sections",
            value = feedPrefs.rawSections.get(),
            origin = BackupPreferenceSanitizer.Origin.PROJECT_NOX,
            existingLocalValue = "",
        )
        assertTrue(sanitizerSaved is BackupPreferenceSanitizer.Decision.Accept)
        assertTrue(sanitizerFeed is BackupPreferenceSanitizer.Decision.Accept)

        savedPrefs.remove(created.id)
        assertTrue(savedPrefs.forSource(555L).isEmpty())
    }

    @Test
    fun `FeedViewModel executes SAVED_SEARCH section reconstructing AnimeFilterList on source`() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        val store = InMemoryPreferenceStore()
        val savedPrefs = SavedSearchPreferences(store)
        val feedPrefs = FeedPreferences(store)

        val capturedQueries = mutableListOf<String>()
        var capturedSelectState = -1
        var capturedCheckState = false

        val fakeAnimeSource = object : AnimeCatalogueSource {
            override val id = 777L
            override val name = "AnimeTestBR"
            override val lang = "pt-BR"
            override val supportsLatest = true

            override fun getFilterList(): AnimeFilterList = AnimeFilterList(
                listOf(
                    FakeAnimeSelect("Áudio", arrayOf("Todos", "Dublado", "Legendado"), state = 0),
                    FakeAnimeCheck("Somente Filmes", state = false),
                ),
            )

            override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
                capturedQueries += query
                capturedSelectState = (filters[0] as AnimeFilter.Select<*>).state
                capturedCheckState = (filters[1] as AnimeFilter.CheckBox).state
                val anime = SAnime.create().apply {
                    url = "/anime/frieren-dub"
                    title = "Sousou no Frieren (Dublado)"
                }
                return AnimesPage(listOf(anime), false)
            }

            override suspend fun getPopularAnime(page: Int) = AnimesPage(emptyList(), false)
            override suspend fun getLatestUpdates(page: Int) = AnimesPage(emptyList(), false)
            override fun fetchPopularAnime(page: Int): rx.Observable<AnimesPage> = rx.Observable.empty()
            override fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList): rx.Observable<AnimesPage> =
                rx.Observable.empty()
            override fun fetchLatestUpdates(page: Int): rx.Observable<AnimesPage> = rx.Observable.empty()
            override suspend fun getAnimeDetails(anime: SAnime) = anime
            override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> = emptyList()
        }

        val configuredFilters = fakeAnimeSource.getFilterList()
        (configuredFilters[0] as AnimeFilter.Select<*>).state = 1
        (configuredFilters[1] as AnimeFilter.CheckBox).state = true
        val saved = savedPrefs.add(
            sourceId = 777L,
            name = "Filmes Dublados",
            query = "",
            filtersJson = SourceFilterSerializer.serialize(configuredFilters),
        )
        feedPrefs.add(
            FeedSection(
                id = "sec-anime-dub",
                sourceId = 777L,
                sourceName = "AnimeTestBR",
                media = "Anime",
                kind = FeedSectionKind.SAVED_SEARCH,
                query = "",
                savedSearchId = saved.id,
                savedSearchName = saved.name,
                filtersJson = saved.filtersJson,
            ),
        )

        val vm = FeedViewModel(
            getEnabledSources = mockk { every { subscribe() } returns flowOf(emptyList()) },
            getLibraryManga = mockk { coEvery { await() } returns emptyList() },
            getEnabledAnimeSources = mockk { every { subscribe() } returns flowOf(emptyList()) },
            getEnabledNovelSources = mockk { every { subscribe() } returns flowOf(emptyList()) },
            novelExtensionManager = mockk { every { installedExtensions } returns MutableStateFlow(emptyList()) },
            sourceManager = mockk { every { get(777L) } returns fakeAnimeSource },
            networkToLocalManga = mockk {
                coEvery { this@mockk.invoke(ofType<List<Manga>>()) } answers {
                    firstArg<List<Manga>>().mapIndexed { idx, m -> m.copy(id = idx + 1L) }
                }
            },
            feedPreferences = feedPrefs,
            ioDispatcher = Dispatchers.Default,
            sourceTimeoutMs = 1_000L,
            batchTimeoutMs = 2_000L,
            savedSearchPreferences = savedPrefs,
        )

        vm.load("Anime")
        val state = withTimeout(5_000L) {
            vm.state.first { it is FeedViewModel.State.Success && !it.isRefreshing } as FeedViewModel.State.Success
        }

        assertTrue(state.isConfigured)
        assertFalse(state.rows.isEmpty())
        assertEquals("Sousou no Frieren (Dublado)", state.rows.single().entries.single().title)
        assertEquals(listOf(""), capturedQueries)
        assertEquals(1, capturedSelectState)
        assertTrue(capturedCheckState)
    }

    @Test
    fun `FeedViewModel retries lazy getFilterList until real filters populate`() = runBlocking {
        Dispatchers.setMain(Dispatchers.Default)
        val store = InMemoryPreferenceStore()
        val savedPrefs = SavedSearchPreferences(store)
        val feedPrefs = FeedPreferences(store)

        var filterCalls = 0
        var capturedSelectState = -1

        val lazyAnimeSource = object : AnimeCatalogueSource {
            override val id = 778L
            override val name = "LazyAnimeBR"
            override val lang = "pt-BR"
            override val supportsLatest = true

            override fun getFilterList(): AnimeFilterList {
                filterCalls++
                return if (filterCalls <= 2) {
                    AnimeFilterList(
                        listOf(
                            object : AnimeFilter.Header("Aperte 'Redefinir' para tentar mostrar os filtros") {},
                        ),
                    )
                } else {
                    AnimeFilterList(
                        listOf(
                            FakeAnimeSelect("Áudio", arrayOf("Todos", "Dublado", "Legendado"), state = 0),
                        ),
                    )
                }
            }

            override suspend fun getSearchAnime(page: Int, query: String, filters: AnimeFilterList): AnimesPage {
                capturedSelectState = (filters[0] as AnimeFilter.Select<*>).state
                val anime = SAnime.create().apply {
                    url = "/anime/solo-dub"
                    title = "Solo Leveling (Dublado)"
                }
                return AnimesPage(listOf(anime), false)
            }

            override suspend fun getPopularAnime(page: Int) = AnimesPage(emptyList(), false)
            override suspend fun getLatestUpdates(page: Int) = AnimesPage(emptyList(), false)
            override fun fetchPopularAnime(page: Int): rx.Observable<AnimesPage> = rx.Observable.empty()
            override fun fetchSearchAnime(page: Int, query: String, filters: AnimeFilterList): rx.Observable<AnimesPage> =
                rx.Observable.empty()
            override fun fetchLatestUpdates(page: Int): rx.Observable<AnimesPage> = rx.Observable.empty()
            override suspend fun getAnimeDetails(anime: SAnime) = anime
            override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> = emptyList()
        }

        val fullTemplate = AnimeFilterList(
            listOf(FakeAnimeSelect("Áudio", arrayOf("Todos", "Dublado", "Legendado"), state = 1)),
        )
        val saved = savedPrefs.add(
            sourceId = 778L,
            name = "Anime Dublado",
            query = "",
            filtersJson = SourceFilterSerializer.serialize(fullTemplate),
        )
        feedPrefs.add(
            FeedSection(
                id = "sec-lazy-anime",
                sourceId = 778L,
                sourceName = "LazyAnimeBR",
                media = "Anime",
                kind = FeedSectionKind.SAVED_SEARCH,
                query = "",
                savedSearchId = saved.id,
                savedSearchName = saved.name,
                filtersJson = saved.filtersJson,
            ),
        )

        val vm = FeedViewModel(
            getEnabledSources = mockk { every { subscribe() } returns flowOf(emptyList()) },
            getLibraryManga = mockk { coEvery { await() } returns emptyList() },
            getEnabledAnimeSources = mockk { every { subscribe() } returns flowOf(emptyList()) },
            getEnabledNovelSources = mockk { every { subscribe() } returns flowOf(emptyList()) },
            novelExtensionManager = mockk { every { installedExtensions } returns MutableStateFlow(emptyList()) },
            sourceManager = mockk { every { get(778L) } returns lazyAnimeSource },
            networkToLocalManga = mockk {
                coEvery { this@mockk.invoke(ofType<List<Manga>>()) } answers {
                    firstArg<List<Manga>>().mapIndexed { idx, m -> m.copy(id = idx + 1L) }
                }
            },
            feedPreferences = feedPrefs,
            ioDispatcher = Dispatchers.Default,
            sourceTimeoutMs = 5_000L,
            batchTimeoutMs = 6_000L,
            savedSearchPreferences = savedPrefs,
        )

        vm.load("Anime")
        val state = withTimeout(6_000L) {
            vm.state.first { it is FeedViewModel.State.Success && !it.isRefreshing } as FeedViewModel.State.Success
        }

        assertFalse(state.rows.isEmpty())
        assertEquals("Solo Leveling (Dublado)", state.rows.single().entries.single().title)
        assertEquals(1, capturedSelectState)
    }
}

private class PersistentInMemoryStore : tachiyomi.core.common.preference.PreferenceStore {
    private val map = java.util.concurrent.ConcurrentHashMap<String, Any?>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> pref(key: String, defaultValue: T): tachiyomi.core.common.preference.Preference<T> =
        object : tachiyomi.core.common.preference.Preference<T> {
            private val flow = MutableStateFlow((map[key] as? T) ?: defaultValue)
            override fun key(): String = key
            override fun get(): T = (map[key] as? T) ?: defaultValue
            override fun set(value: T) {
                map[key] = value
                flow.value = value
            }
            override fun isSet(): Boolean = map.containsKey(key)
            override fun delete() {
                map.remove(key)
                flow.value = defaultValue
            }
            override fun defaultValue(): T = defaultValue
            override fun changes(): kotlinx.coroutines.flow.Flow<T> = flow
            override fun stateIn(scope: kotlinx.coroutines.CoroutineScope): kotlinx.coroutines.flow.StateFlow<T> =
                MutableStateFlow(get())
        }

    override fun getString(key: String, defaultValue: String) = pref(key, defaultValue)
    override fun getLong(key: String, defaultValue: Long) = pref(key, defaultValue)
    override fun getInt(key: String, defaultValue: Int) = pref(key, defaultValue)
    override fun getFloat(key: String, defaultValue: Float) = pref(key, defaultValue)
    override fun getBoolean(key: String, defaultValue: Boolean) = pref(key, defaultValue)
    override fun getStringSet(key: String, defaultValue: Set<String>) = pref(key, defaultValue)
    override fun <T> getObjectFromString(key: String, defaultValue: T, serializer: (T) -> String, deserializer: (String) -> T) = pref(key, defaultValue)
    override fun <T> getObjectFromInt(key: String, defaultValue: T, serializer: (T) -> Int, deserializer: (Int) -> T) = pref(key, defaultValue)
    override fun <T> getObjectSetFromStringSet(key: String, defaultValue: Set<T>, serializer: (T) -> String, deserializer: (String) -> T?) = pref(key, defaultValue)
    override fun getAll(): Map<String, *> = map
}
