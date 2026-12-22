package eu.kanade.domain.manga

import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class SourceRelatedAnimeTest {

    private val current = SAnime(url = "/season-1", title = "Season 1")

    private fun source(supported: Boolean = true, disabled: Boolean = false) = mockk<AnimeCatalogueSource> {
        every { supportsRelatedAnimes } returns supported
        every { disableRelatedAnimes } returns disabled
    }

    @Test
    fun `keeps the extension order and drops the current title and duplicates`() = runTest {
        val source = source()
        coEvery { source.fetchRelatedAnimeList(any()) } returns listOf(
            SAnime(url = "/season-2", title = "Season 2"),
            current,
            SAnime(url = "/movie", title = "Movie"),
            SAnime(url = "/season-2", title = "Season 2"),
        )

        val related = source.fetchSourceRelatedAnime(current, 1_000)

        assertEquals(listOf("/season-2", "/movie"), related.map { it.url })
    }

    @Test
    fun `does not call sources without related titles`() = runTest {
        val unsupported = source(supported = false)
        val disabled = source(disabled = true)

        assertEquals(emptyList<SAnime>(), unsupported.fetchSourceRelatedAnime(current, 1_000))
        assertEquals(emptyList<SAnime>(), disabled.fetchSourceRelatedAnime(current, 1_000))
        coVerify(exactly = 0) { unsupported.fetchRelatedAnimeList(any()) }
        coVerify(exactly = 0) { disabled.fetchRelatedAnimeList(any()) }
    }

    @Test
    fun `a failing or slow source yields an empty list`() = runTest {
        val failing = source()
        coEvery { failing.fetchRelatedAnimeList(any()) } throws UnsupportedOperationException()
        val slow = source()
        coEvery { slow.fetchRelatedAnimeList(any()) } coAnswers { awaitCancellation() }

        assertEquals(emptyList<SAnime>(), failing.fetchSourceRelatedAnime(current, 1_000))
        assertEquals(emptyList<SAnime>(), slow.fetchSourceRelatedAnime(current, 1_000))
    }
}
