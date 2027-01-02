package eu.kanade.tachiyomi.source

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import okhttp3.Request
import okhttp3.Response
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AndroidSourceManagerCoexistenceTest {

    private val sharedId = 3_298_973_071_492_789_784L

    private class FakeMangaSource(
        override val id: Long,
        override val name: String,
        override val lang: String = "pt-BR",
    ) : Source {
        override val supportsLatest: Boolean = true
        override suspend fun getPopularManga(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) = MangasPage(emptyList(), false)
        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ) = throw UnsupportedOperationException()
        override suspend fun getPageList(chapter: SChapter): List<Page> = emptyList()
    }

    private class FakeNovelSource(
        override val id: Long,
        override val name: String,
        override val lang: String = "pt-BR",
    ) : Source, INovelSource {
        override val supportsLatest: Boolean = true
        override suspend fun getPopularManga(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getLatestUpdates(page: Int) = MangasPage(emptyList(), false)
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList) = MangasPage(emptyList(), false)
        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ) = throw UnsupportedOperationException()
        override suspend fun getPageList(chapter: SChapter): List<Page> = emptyList()
    }

    private class FakeAnimeHttpSource(
        override val id: Long,
        override val name: String,
        override val lang: String = "pt-BR",
    ) : AnimeHttpSource() {
        override val baseUrl: String = "https://example.test"
        override val supportsLatest: Boolean = true
        override fun popularAnimeRequest(page: Int): Request = throw UnsupportedOperationException()
        override fun popularAnimeParse(response: Response): AnimesPage = throw UnsupportedOperationException()
        override fun searchAnimeRequest(page: Int, query: String, filters: AnimeFilterList): Request = throw UnsupportedOperationException()
        override fun searchAnimeParse(response: Response): AnimesPage = throw UnsupportedOperationException()
        override fun latestUpdatesRequest(page: Int): Request = throw UnsupportedOperationException()
        override fun latestUpdatesParse(response: Response): AnimesPage = throw UnsupportedOperationException()
        override fun animeDetailsParse(response: Response): SAnime = throw UnsupportedOperationException()
        override fun episodeListParse(response: Response): List<SEpisode> = throw UnsupportedOperationException()
        override fun episodeVideoParse(response: Response): SEpisode = throw UnsupportedOperationException()
        override fun seasonListParse(response: Response): List<SAnime> = throw UnsupportedOperationException()
        override fun hosterListParse(response: Response): List<Hoster> = throw UnsupportedOperationException()
        override fun videoListParse(response: Response, hoster: Hoster): List<Video> = throw UnsupportedOperationException()
        override fun videoListParse(response: Response): List<Video> = throw UnsupportedOperationException()
        override fun videoUrlParse(response: Response): String = throw UnsupportedOperationException()
    }

    @Test
    fun `colliding manga and anime sources coexist regardless of order`() {
        val manga = FakeMangaSource(sharedId, "Tomato")
        val anime = FakeAnimeHttpSource(sharedId, "Tomato")
        val expectedAnimeId = AnimeHttpSource.toAnimeSourceId(sharedId)

        for (input in listOf(listOf(manga, anime), listOf(anime, manga))) {
            val resolved = resolveRegisteredSources(input)
            assertEquals(2, resolved.sources.size)
            assertEquals(manga, resolved.sources[sharedId])
            assertFalse(resolved.sources[sharedId] is AnimeSource)

            val registeredAnime = resolved.sources[expectedAnimeId]
            assertNotNull(registeredAnime)
            assertTrue(registeredAnime is AnimeHttpSource)
            assertEquals(expectedAnimeId, registeredAnime!!.id)
            assertEquals("Tomato", registeredAnime.name)
            assertEquals(setOf(expectedAnimeId), resolved.aliasedAnimeIds)
        }
    }

    @Test
    fun `generic colliding pairs across multiple names and streaming coexist`() {
        val idA = 1_111_222_333_444L
        val idB = 9_999_888_777_666L
        val mangaA = FakeMangaSource(idA, "HomonymousA")
        val animeA = FakeAnimeHttpSource(idA, "HomonymousA")
        val mangaB = FakeMangaSource(idB, "HomonymousB")
        val externalAnimeB = FakeAnimeHttpSource(idB, "ExternalStreamB")
        val novelA = FakeNovelSource(idA, "HomonymousA Novel")

        val resolved = resolveRegisteredSources(
            extensionsSources = listOf(mangaA, animeA, mangaB),
            novelSources = listOf(novelA),
            externalAnimeSources = listOf(externalAnimeB),
        )
        assertEquals(5, resolved.sources.size)
        assertEquals(mangaA, resolved.sources[idA])
        assertEquals(mangaB, resolved.sources[idB])
        assertTrue(resolved.sources[AnimeHttpSource.toAnimeSourceId(idA)] is AnimeSource)
        assertTrue(resolved.sources[AnimeHttpSource.toAnimeSourceId(idB)] is AnimeSource)
        assertEquals(1, resolved.aliasedNovelIds.size)
        val aliasedNovelId = resolved.aliasedNovelIds.first()
        assertNotEquals(idA, aliasedNovelId)
        assertTrue(resolved.sources[aliasedNovelId] is INovelSource)
    }

    @Test
    fun `non colliding anime source keeps its original id`() {
        val uniqueId = 123_456_789L
        val anime = FakeAnimeHttpSource(uniqueId, "UniqueAnime")
        val resolved = resolveRegisteredSources(listOf(anime))

        assertEquals(anime, resolved.sources[uniqueId])
        assertTrue(resolved.aliasedAnimeIds.isEmpty())
    }

    @Test
    fun `duplicate identical manga sources by name lang and baseUrl are deduplicated`() {
        val makeHttp = { id: Long, name: String, url: String ->
            object : eu.kanade.tachiyomi.source.online.HttpSource() {
                override val id = id
                override val name = name
                override val lang = "pt-BR"
                override val baseUrl = url
                override val supportsLatest = true
                override fun popularMangaRequest(page: Int): Request = throw UnsupportedOperationException()
                override fun popularMangaParse(response: Response) = throw UnsupportedOperationException()
                override fun latestUpdatesRequest(page: Int): Request = throw UnsupportedOperationException()
                override fun latestUpdatesParse(response: Response) = throw UnsupportedOperationException()
                override fun searchMangaRequest(page: Int, query: String, filters: FilterList): Request = throw UnsupportedOperationException()
                override fun searchMangaParse(response: Response) = throw UnsupportedOperationException()
                override fun mangaDetailsParse(response: Response) = throw UnsupportedOperationException()
                override fun chapterListParse(response: Response) = throw UnsupportedOperationException()
                override fun pageListParse(response: Response) = throw UnsupportedOperationException()
                override fun imageUrlParse(response: Response) = throw UnsupportedOperationException()
            }
        }
        val kuroA = makeHttp(1001L, "KuroMangas", "https://kuromangas.com")
        val kuroB = makeHttp(2002L, "KuroMangas", "https://kuromangas.com/")
        val resolved = resolveRegisteredSources(listOf(kuroA, kuroB))
        assertEquals(1, resolved.sources.values.count { it.name == "KuroMangas" })
        assertEquals(kuroA, resolved.legacyAliases[2002L])
    }
}
