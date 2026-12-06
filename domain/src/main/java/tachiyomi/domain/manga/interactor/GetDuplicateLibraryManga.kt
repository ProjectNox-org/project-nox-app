package tachiyomi.domain.manga.interactor

import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.manga.service.MediaTypeResolver

/**
 * Library entries that look like [manga]: same title, or the same remote tracker entry.
 *
 * A duplicate only counts inside the same media family. A manga, an anime and a novel that share a
 * title are three different entries; reporting them as duplicates blocked adding the second one.
 */
class GetDuplicateLibraryManga(
    private val mangaRepository: MangaRepository,
    private val mediaTypeResolver: MediaTypeResolver,
) {

    suspend operator fun invoke(manga: Manga): List<MangaWithChapterCount> {
        val candidates = mangaRepository.getDuplicateLibraryManga(manga.id, manga.title.lowercase())
        if (candidates.isEmpty()) return candidates

        val bucket = mediaTypeResolver.contentTypeOf(manga.source, manga.id) ?: return candidates
        return candidates.filter { candidate ->
            val candidateBucket = mediaTypeResolver.contentTypeOf(candidate.manga.source, candidate.manga.id)
            // Unknown media type: keep the candidate rather than hide a real duplicate.
            candidateBucket == null || candidateBucket == bucket
        }
    }
}
