package eu.kanade.tachiyomi.r27

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.animesource.model.AnimeFilterList
import eu.kanade.tachiyomi.animesource.model.AnimesPage
import eu.kanade.tachiyomi.animesource.model.SAnime
import eu.kanade.tachiyomi.animesource.model.SEpisode
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import eu.kanade.tachiyomi.source.resolveRegisteredSources
import okhttp3.Response
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class R27ExtensionCompatTest {

    private fun fakeMangaSource(id: Long, name: String, lang: String): Source = object : Source {
        override val id: Long = id
        override val name: String = name
        override val lang: String = lang
        override val supportsLatest: Boolean = false
        override suspend fun getPopularManga(page: Int): MangasPage = MangasPage(emptyList(), false)
        override suspend fun getLatestUpdates(page: Int): MangasPage = MangasPage(emptyList(), false)
        override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
            MangasPage(emptyList(), false)
        override suspend fun getMangaUpdate(
            manga: SManga,
            chapters: List<SChapter>,
            fetchDetails: Boolean,
            fetchChapters: Boolean,
        ): SMangaUpdate = SMangaUpdate(manga, chapters)
        override suspend fun getPageList(chapter: SChapter): List<Page> = emptyList()
    }

    private fun fakeAnimeSource(id: Long, name: String, lang: String): AnimeSource = object : AnimeSource {
        override val id: Long = id
        override val name: String = name
        override val lang: String = lang
        override suspend fun getAnimeDetails(anime: SAnime): SAnime = anime
        override suspend fun getEpisodeList(anime: SAnime): List<SEpisode> = emptyList()
        override suspend fun getVideoList(episode: SEpisode): List<Video> = emptyList()
    }

    @Test
    fun `homonymous manga and anime sources sharing raw id coexist via namespaced alias`() {
        val sharedId = 3298973071492789784L // Tomato real-world colliding ID pattern
        val manga = fakeMangaSource(sharedId, "Tomato", "pt-BR")
        val anime = fakeAnimeSource(sharedId, "Tomato", "pt-BR")

        val bundle = resolveRegisteredSources(extensionsSources = listOf(manga, anime))

        assertEquals(manga, bundle.sources[sharedId], "Manga source must keep canonical positive ID")
        val aliasedAnimeId = AnimeHttpSource.toAnimeSourceId(sharedId)
        assertNotEquals(sharedId, aliasedAnimeId)
        assertTrue(aliasedAnimeId < 0L)
        assertNotNull(bundle.sources[aliasedAnimeId], "Anime source must be registered under negative aliased ID")
        assertTrue(bundle.aliasedAnimeIds.contains(aliasedAnimeId))
        assertTrue(bundle.sources[aliasedAnimeId] is AnimeSource)
    }

    @Test
    fun `already-negative anime source preserves legacy positive alias lookup`() {
        val rawPositive = 1234567890L
        val negId = AnimeHttpSource.toAnimeSourceId(rawPositive)
        val anime = fakeAnimeSource(negId, "AnimeTest", "pt-BR")

        val bundle = resolveRegisteredSources(extensionsSources = listOf(anime))

        assertEquals(anime, bundle.sources[negId])
        assertEquals(anime, bundle.legacyAliases[rawPositive])
    }

    @Test
    fun `more than 18 distinct pt-BR manga and anime sources stay registered simultaneously`() {
        val mangaList = (1L..30L).map { i -> fakeMangaSource(1000L + i, "MangaPT $i", "pt-BR") }
        val animeList = (1L..25L).map { i -> fakeAnimeSource(2000L + i, "AnimePT $i", "pt-BR") }

        val bundle = resolveRegisteredSources(extensionsSources = mangaList + animeList)

        assertEquals(55, bundle.sources.size)
        assertTrue(mangaList.all { bundle.sources[it.id] === it })
        assertTrue(animeList.all { bundle.sources[it.id] === it })
    }
}
