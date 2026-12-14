package tachiyomi.domain.manga.interactor

import io.kotest.matchers.collections.shouldHaveSize
import io.kotest.matchers.shouldBe
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.service.MediaTypeResolver
import tachiyomi.domain.manga.service.TitleNormalizer
import tachiyomi.domain.merge.model.ContentType
import tachiyomi.domain.track.interactor.GetTracksPerManga
import tachiyomi.domain.track.model.Track

class FindAllLibraryDuplicatesTest {

    @Test
    fun `TitleNormalizer normalizes accents, punctuation, casing, and edition tags`() {
        val a = TitleNormalizer.normalizeForDuplicate("Solo Leveling!")
        val b = TitleNormalizer.normalizeForDuplicate("solo-leveling (Official)")
        val c = TitleNormalizer.normalizeForDuplicate("  SOLO   LEVELING [PT-BR]  ")
        a shouldBe "solo leveling"
        b shouldBe "solo leveling"
        c shouldBe "solo leveling"

        TitleNormalizer.normalizeForDuplicate("Crônicas de Fogo: Edição!") shouldBe "cronicas de fogo edicao"
    }

    @Test
    fun `clusters normalized titles and shared trackers while strictly separating MANGA, ANIME, and NOVEL`() = runTest {
        val lib = listOf(
            libManga(1L, 100L, "Solo Leveling", 200L),
            libManga(2L, 101L, "Solo-Leveling (Official)!", 180L),
            libManga(3L, 200L, "Solo Leveling", 25L), // ANIME — must NOT collide with MANGA
            libManga(4L, 201L, "Solo Leveling [Dublado]", 25L), // ANIME duplicate of #3
            libManga(5L, 300L, "Solo Leveling", 270L), // NOVEL — must NOT collide with MANGA or ANIME
            libManga(6L, 102L, "Tensei Shitara Slime", 110L),
            libManga(7L, 103L, "That Time I Got Reincarnated", 95L), // Different title, SAME AniList tracker!
            libManga(8L, 104L, "One Piece", 1100L), // Unique
        )

        val getLib = mockk<GetLibraryManga> {
            coEvery { await() } returns lib
        }
        val tracks = mapOf(
            6L to listOf(track(mangaId = 6L, trackerId = 2L, remoteId = 86399L)),
            7L to listOf(track(mangaId = 7L, trackerId = 2L, remoteId = 86399L)),
        )
        val getTracks = mockk<GetTracksPerManga> {
            every { subscribe() } returns flowOf(tracks)
        }
        val mediaResolver = mockk<MediaTypeResolver> {
            coEvery { contentTypeOf(100L, 1L) } returns ContentType.MANGA
            coEvery { contentTypeOf(101L, 2L) } returns ContentType.MANGA
            coEvery { contentTypeOf(200L, 3L) } returns ContentType.ANIME
            coEvery { contentTypeOf(201L, 4L) } returns ContentType.ANIME
            coEvery { contentTypeOf(300L, 5L) } returns ContentType.NOVEL
            coEvery { contentTypeOf(102L, 6L) } returns ContentType.MANGA
            coEvery { contentTypeOf(103L, 7L) } returns ContentType.MANGA
            coEvery { contentTypeOf(104L, 8L) } returns ContentType.MANGA
        }

        val interactor = FindAllLibraryDuplicates(getLib, getTracks, mediaResolver)
        val groups = interactor.await()

        groups shouldHaveSize 3

        val mangaTitleGroup = groups.first { it.mediaType == ContentType.MANGA && it.matchReason == DuplicateMatchReason.NORMALIZED_TITLE }
        mangaTitleGroup.entries.map { it.manga.id }.toSet() shouldBe setOf(1L, 2L)

        val mangaTrackerGroup = groups.first { it.mediaType == ContentType.MANGA && it.matchReason == DuplicateMatchReason.SHARED_TRACKER }
        mangaTrackerGroup.entries.map { it.manga.id }.toSet() shouldBe setOf(6L, 7L)

        val animeGroup = groups.first { it.mediaType == ContentType.ANIME }
        animeGroup.entries.map { it.manga.id }.toSet() shouldBe setOf(3L, 4L)

        // NOVEL #5 and unique MANGA #8 must NOT be reported as duplicates
        groups.flatMap { it.entries }.none { it.manga.id == 5L || it.manga.id == 8L } shouldBe true
    }

    @Test
    fun `isolates duplicate clusters strictly within MANGA ANIME and NOVEL when titles match`() = runTest {
        val lib = listOf(
            libManga(10L, 100L, "O Mestre Espadachim Criado Pelas Estrelas", 80L),
            libManga(11L, 101L, "O Mestre Espadachim Criado Pelas Estrelas [PT-BR]", 75L),
            libManga(12L, 300L, "O Mestre Espadachim Criado Pelas Estrelas", 120L),
        )
        val getLib = mockk<GetLibraryManga> { coEvery { await() } returns lib }
        val getTracks = mockk<GetTracksPerManga> { every { subscribe() } returns flowOf(emptyMap()) }
        val mediaResolver = mockk<MediaTypeResolver> {
            coEvery { contentTypeOf(100L, 10L) } returns ContentType.MANGA
            coEvery { contentTypeOf(101L, 11L) } returns ContentType.MANGA
            coEvery { contentTypeOf(300L, 12L) } returns ContentType.NOVEL
        }
        val groups = FindAllLibraryDuplicates(getLib, getTracks, mediaResolver).await()
        groups shouldHaveSize 1
        groups.single().mediaType shouldBe ContentType.MANGA
        groups.single().entries.map { it.manga.id }.toSet() shouldBe setOf(10L, 11L)
    }

    @Test
    fun `scales cleanly off main thread on 1150-work synthetic library`() = runTest {
        val lib = (1L..1150L).map { id ->
            val mod = id % 450L
            val source = when {
                id <= 500L -> 100L + (id % 3L)
                id <= 850L -> 200L + (id % 2L)
                else -> 300L
            }
            libManga(id, source, "Series Title #$mod", 50L + (id % 100L))
        }
        val getLib = mockk<GetLibraryManga> { coEvery { await() } returns lib }
        val getTracks = mockk<GetTracksPerManga> { every { subscribe() } returns flowOf(emptyMap()) }
        val mediaResolver = mockk<MediaTypeResolver> {
            coEvery { contentTypeOf(any(), any()) } answers {
                val src = firstArg<Long>()
                when {
                    src in 100L..199L -> ContentType.MANGA
                    src in 200L..299L -> ContentType.ANIME
                    else -> ContentType.NOVEL
                }
            }
        }
        val t0 = System.nanoTime()
        val groups = FindAllLibraryDuplicates(getLib, getTracks, mediaResolver).await()
        val ms = (System.nanoTime() - t0) / 1_000_000L
        (groups.isNotEmpty()) shouldBe true
        (ms < 5_000L) shouldBe true
    }

    private fun libManga(id: Long, source: Long, title: String, totalChapters: Long): LibraryManga {
        val m = Manga.create().copy(id = id, source = source, title = title, favorite = true)
        return LibraryManga(
            manga = m,
            categories = listOf(0L),
            totalChapters = totalChapters,
            readCount = 0L,
            bookmarkCount = 0L,
            latestUpload = 0L,
            chapterFetchedAt = 0L,
            lastRead = 0L,
        )
    }

    private fun track(mangaId: Long, trackerId: Long, remoteId: Long) = Track(
        id = mangaId,
        mangaId = mangaId,
        trackerId = trackerId,
        remoteId = remoteId,
        libraryId = null,
        title = "",
        lastChapterRead = 0.0,
        totalChapters = 0L,
        status = 1L,
        score = 0.0,
        remoteUrl = "",
        startDate = 0L,
        finishDate = 0L,
        private = false,
    )
}
