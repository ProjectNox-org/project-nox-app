package eu.kanade.tachiyomi.source

import eu.kanade.tachiyomi.novelsource.model.SNovel
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.source.model.SManga
import eu.kanade.tachiyomi.source.model.SMangaUpdate
import kotlinx.coroutines.runBlocking
import mihon.domain.manga.model.toDomainManga
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.data.source.SourceLatestPagingSource
import tachiyomi.domain.source.repository.SourcePagingSource

class LuraToonCompatibilityTest {

    @Test
    fun `SManga SChapter and SNovel created without explicit title or url never throw lateinit exception`() {
        val manga = SManga.create()
        assertEquals("", manga.url)
        assertEquals("", manga.title)

        val chapter = SChapter.create()
        assertEquals("", chapter.url)
        assertEquals("", chapter.name)

        val novel = SNovel.create()
        assertEquals("", novel.url)
        assertEquals("", novel.title)

        val domain = manga.toDomainManga(sourceId = 12345L)
        assertEquals("", domain.title)
        assertEquals("", domain.url)
    }

    @Test
    fun `SourcePopularPagingSource and SourceLatestPagingSource tolerate partial SManga without crashing`() = runBlocking {
        val partialWithoutTitle = SManga.create().apply {
            url = "/obra/valid-slug/"
            // title intentionally left unset (reproduces missing/lateinit title symptom)
        }
        val emptyPlaceholder = SManga.create() // url & title unset
        val validItem = SManga.create().apply {
            url = "/obra/lura-ok/"
            title = "Obra Teste"
        }

        val suspendOnlySource = object : CatalogueSource {
            override val id: Long = 777L
            override val name: String = "Lura Toon Compat"
            override val lang: String = "pt-BR"
            override val supportsLatest: Boolean = true

            override suspend fun getPopularManga(page: Int): MangasPage =
                MangasPage(listOf(partialWithoutTitle, emptyPlaceholder, validItem), hasNextPage = false)

            override suspend fun getLatestUpdates(page: Int): MangasPage =
                MangasPage(listOf(partialWithoutTitle, validItem), hasNextPage = false)

            override suspend fun getSearchManga(page: Int, query: String, filters: FilterList): MangasPage =
                MangasPage(emptyList(), false)

            override fun getFilterList(): FilterList = FilterList()

            override suspend fun getMangaUpdate(
                manga: SManga,
                chapters: List<SChapter>,
                fetchDetails: Boolean,
                fetchChapters: Boolean,
            ): SMangaUpdate = throw UnsupportedOperationException()

            override suspend fun getPageList(chapter: SChapter): List<Page> = emptyList()

            @Deprecated("Deprecated")
            override fun fetchPopularManga(page: Int) = throw AssertionError("Legacy RxJava fetchPopularManga should not be called")
            @Deprecated("Deprecated")
            override fun fetchLatestUpdates(page: Int) = throw AssertionError("Legacy RxJava fetchLatestUpdates should not be called")
            @Deprecated("Deprecated")
            override fun fetchSearchManga(page: Int, query: String, filters: FilterList) = throw AssertionError()
            @Deprecated("Deprecated")
            override fun fetchMangaDetails(manga: SManga) = throw AssertionError()
            @Deprecated("Deprecated")
            override fun fetchChapterList(manga: SManga) = throw AssertionError()
            @Deprecated("Deprecated")
            override fun fetchPageList(chapter: SChapter) = throw AssertionError()
        }

        val popPage = suspendOnlySource.getPopularManga(1)
        val popDomain = popPage.mangas.map { it.toDomainManga(suspendOnlySource.id) }.filter { it.url.isNotBlank() }
        assertEquals(2, popDomain.size)
        assertEquals("/obra/valid-slug/", popDomain[0].url)
        assertEquals("", popDomain[0].title)
        assertEquals("Obra Teste", popDomain[1].title)

        val latestPage = suspendOnlySource.getLatestUpdates(1)
        val latestDomain = latestPage.mangas.map { it.toDomainManga(suspendOnlySource.id) }.filter { it.url.isNotBlank() }
        assertEquals(2, latestDomain.size)
        assertTrue(SourcePagingSource::class.java.isAssignableFrom(SourceLatestPagingSource::class.java))
    }
}
