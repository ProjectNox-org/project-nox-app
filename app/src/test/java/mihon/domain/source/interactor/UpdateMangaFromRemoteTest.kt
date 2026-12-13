package mihon.domain.source.interactor

import eu.kanade.tachiyomi.source.Source
import io.mockk.coEvery
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.assertThrows
import tachiyomi.domain.manga.model.Manga

class UpdateMangaFromRemoteTest {

    private fun createInteractor() = UpdateMangaFromRemote(
        sourceManager = mockk(relaxed = true),
        chapterRepository = mockk(relaxed = true),
        mangaRepository = mockk(relaxed = true),
        syncChaptersWithSource = mockk(relaxed = true),
        coverCache = mockk(relaxed = true),
        libraryPreferences = mockk(relaxed = true),
        downloadManager = mockk(relaxed = true),
    )

    private fun brokenSource(error: Throwable): Source = mockk(relaxed = true) {
        coEvery { getMangaUpdate(any(), any(), any(), any()) } throws error
    }

    @Test
    fun `extension NotImplementedError or LinkageError returns Result failure without crashing app`() = runTest {
        val interactor = createInteractor()
        val manga = Manga.create().copy(id = 42L, source = 9001L, url = "/manga/test", title = "Test")

        val result = interactor(
            source = brokenSource(NotImplementedError("An operation is not implemented.")),
            manga = manga,
            fetchDetails = true,
            fetchChapters = true,
        )

        assertTrue(result.isFailure)
        assertTrue(result.exceptionOrNull() is NotImplementedError)
    }

    @Test
    fun `coroutine CancellationException is rethrown instead of swallowed as Result failure`() = runTest {
        val interactor = createInteractor()
        val manga = Manga.create().copy(id = 43L, source = 9001L, url = "/manga/cancel", title = "Cancel")

        assertThrows<CancellationException> {
            interactor(
                source = brokenSource(CancellationException("cancelled")),
                manga = manga,
                fetchDetails = true,
            )
        }
    }
}
