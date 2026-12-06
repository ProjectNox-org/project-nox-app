package tachiyomi.domain.manga.interactor

import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.manga.service.MediaTypeResolver
import tachiyomi.domain.merge.model.ContentType

/**
 * A manga, an anime and a novel that share a title are separate library entries; only the same
 * media family may be reported as a duplicate.
 */
class GetDuplicateLibraryMangaTest {

    private val repository: MangaRepository = mockk()
    private val resolver: MediaTypeResolver = mockk()

    private val interactor = GetDuplicateLibraryManga(repository, resolver)

    @Test
    fun `anime with the same title as a manga is not a duplicate`() = runTest {
        val anime = manga(1L, source = 10L, title = "Berserk")
        val mangaEntry = manga(2L, source = 20L, title = "Berserk")

        coEvery { resolver.contentTypeOf(10L, 1L) } returns ContentType.ANIME
        coEvery { resolver.contentTypeOf(20L, 2L) } returns ContentType.MANGA
        coEvery { repository.getDuplicateLibraryManga(1L, "berserk") } returns
            listOf(MangaWithChapterCount(mangaEntry, 30L))

        interactor(anime) shouldBe emptyList()
    }

    @Test
    fun `novel with the same title as a manga is not a duplicate`() = runTest {
        val novel = manga(1L, source = 10L, title = "Overlord")
        val mangaEntry = manga(2L, source = 20L, title = "Overlord")

        coEvery { resolver.contentTypeOf(10L, 1L) } returns ContentType.NOVEL
        coEvery { resolver.contentTypeOf(20L, 2L) } returns ContentType.MANGA
        coEvery { repository.getDuplicateLibraryManga(1L, "overlord") } returns
            listOf(MangaWithChapterCount(mangaEntry, 12L))

        interactor(novel) shouldBe emptyList()
    }

    @Test
    fun `same media family still reports the duplicate`() = runTest {
        val incoming = manga(1L, source = 10L, title = "Berserk")
        val otherManga = manga(2L, source = 20L, title = "Berserk")

        coEvery { resolver.contentTypeOf(10L, 1L) } returns ContentType.MANGA
        coEvery { resolver.contentTypeOf(20L, 2L) } returns ContentType.MANGA
        coEvery { repository.getDuplicateLibraryManga(1L, "berserk") } returns
            listOf(MangaWithChapterCount(otherManga, 30L))

        interactor(incoming).map { it.manga.id } shouldBe listOf(2L)
    }

    @Test
    fun `unknown media type keeps the candidate`() = runTest {
        val incoming = manga(1L, source = 10L, title = "Berserk")
        val otherManga = manga(2L, source = 20L, title = "Berserk")

        coEvery { resolver.contentTypeOf(10L, 1L) } returns ContentType.ANIME
        coEvery { resolver.contentTypeOf(20L, 2L) } returns null
        coEvery { repository.getDuplicateLibraryManga(1L, "berserk") } returns
            listOf(MangaWithChapterCount(otherManga, 30L))

        interactor(incoming).map { it.manga.id } shouldBe listOf(2L)
    }

    private fun manga(id: Long, source: Long, title: String): Manga = mockk {
        every { this@mockk.id } returns id
        every { this@mockk.source } returns source
        every { this@mockk.title } returns title
    }
}
