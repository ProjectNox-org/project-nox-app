package eu.kanade.domain.manga

import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Test
import tachiyomi.domain.manga.model.Manga

class SourceRelatedAnimeTest {

    private val current = SAnime.create().apply {
        url = "/season-1"
        title = "Season 1"
    }

    private fun anime(url: String, title: String) = SAnime.create().apply {
        this.url = url
        this.title = title
    }

    private fun manga(id: Long, title: String = "Item $id") = Manga.create().copy(id = id, title = title)

    private fun source(supported: Boolean = true, disabled: Boolean = false) = mockk<AnimeCatalogueSource> {
        every { supportsRelatedAnimes } returns supported
        every { disableRelatedAnimes } returns disabled
    }

    @Test
    fun `keeps the extension order and drops the current title, blanks, and duplicates`() = runTest {
        val source = source()
        coEvery { source.fetchRelatedAnimeList(any()) } returns listOf(
            anime("/season-2", "Season 2"),
            current,
            anime("   ", "Blank"),
            anime("/movie", "Movie"),
            anime("/season-2", "Season 2"),
        )

        val related = source.fetchSourceRelatedAnime(current, 1_000)

        assertEquals(listOf("/season-2", "/movie"), related.map { it.url })
    }

    @Test
    fun `does not call sources without related titles or with non-positive timeout`() = runTest {
        val unsupported = source(supported = false)
        val disabled = source(disabled = true)
        val valid = source(supported = true, disabled = false)

        assertEquals(emptyList<SAnime>(), unsupported.fetchSourceRelatedAnime(current, 1_000))
        assertEquals(emptyList<SAnime>(), disabled.fetchSourceRelatedAnime(current, 1_000))
        assertEquals(emptyList<SAnime>(), valid.fetchSourceRelatedAnime(current, 0L))
        assertEquals(emptyList<SAnime>(), valid.fetchSourceRelatedAnime(current, -50L))
        coVerify(exactly = 0) { unsupported.fetchRelatedAnimeList(any()) }
        coVerify(exactly = 0) { disabled.fetchRelatedAnimeList(any()) }
        coVerify(exactly = 0) { valid.fetchRelatedAnimeList(any()) }
    }

    @Test
    fun `a failing or slow source yields an empty list`() = runTest {
        val failing = source()
        coEvery { failing.fetchRelatedAnimeList(any()) } throws UnsupportedOperationException()
        val slow = source()
        coEvery { slow.fetchRelatedAnimeList(any()) } coAnswers { awaitCancellation() }

        assertEquals(emptyList<SAnime>(), failing.fetchSourceRelatedAnime(current, 1_000))
        assertEquals(emptyList<SAnime>(), slow.fetchSourceRelatedAnime(current, 100))
    }

    @Test
    fun `propagates CancellationException instead of swallowing cooperative cancellation`() {
        val cancelled = source()
        coEvery { cancelled.fetchRelatedAnimeList(any()) } throws CancellationException("job cancelled")

        assertThrows(CancellationException::class.java) {
            kotlinx.coroutines.runBlocking {
                cancelled.fetchSourceRelatedAnime(current, 1_000)
            }
        }
    }

    @Test
    fun `merge keeps group and extension related titles first without truncating past limit`() {
        val group = listOf(manga(1L, "Group 1"))
        val sourceRelated = (100L..114L).map { manga(it, "Season/Movie $it") } // 15 items (> 12 limit)
        val library = listOf(manga(105L, "Dup from source"), manga(200L, "Lib 1"))
        val network = listOf(manga(300L, "Net 1"))

        val merged = mergeRecommendationsWithSourceRelated(
            groupSuggestions = group,
            relatedFromSource = sourceRelated,
            librarySuggestions = library,
            networkSuggestions = network,
            defaultLimit = 12,
        )

        // All 1 + 15 = 16 prioritized items survive in exact order, and library/network do not exceed effective limit.
        assertEquals(16, merged.size)
        assertEquals(listOf(1L) + (100L..114L).toList(), merged.map { it.id })
    }

    @Test
    fun `merge caps total at defaultLimit when related titles fit inside limit`() {
        val group = listOf(manga(1L))
        val sourceRelated = listOf(manga(2L), manga(3L))
        val library = (10L..20L).map { manga(it) }
        val network = listOf(manga(99L))

        val merged = mergeRecommendationsWithSourceRelated(
            groupSuggestions = group,
            relatedFromSource = sourceRelated,
            librarySuggestions = library,
            networkSuggestions = network,
            defaultLimit = 12,
        )

        assertEquals(12, merged.size)
        assertEquals(listOf(1L, 2L, 3L), merged.take(3).map { it.id })
    }
}
