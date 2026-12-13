package tachiyomi.domain.manga.interactor

import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaWithChapterCount
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.manga.service.MediaTypeResolver
import tachiyomi.domain.manga.service.TitleNormalizer

/**
 * Library entries that look like [manga]: same normalized title, or the same remote tracker entry.
 *
 * A duplicate only counts inside the same media family. A manga, an anime and a novel that share a
 * title are three different entries; reporting them as duplicates blocked adding the second one.
 */
class GetDuplicateLibraryManga(
    private val mangaRepository: MangaRepository,
    private val mediaTypeResolver: MediaTypeResolver,
) {

    suspend operator fun invoke(manga: Manga): List<MangaWithChapterCount> {
        val rawMatches = mangaRepository.getDuplicateLibraryManga(manga.id, manga.title.lowercase())
        val normTarget = TitleNormalizer.normalizeForDuplicate(manga.title)
        val normalizedExtras = if (normTarget.length >= 2) {
            runCatching { mangaRepository.getLibraryManga() }
                .getOrDefault(emptyList())
                .asSequence()
                .filter { it.manga.id != manga.id }
                .filter { TitleNormalizer.normalizeForDuplicate(it.manga.title) == normTarget }
                .map { MangaWithChapterCount(manga = it.manga, chapterCount = it.totalChapters) }
                .toList()
        } else {
            emptyList()
        }

        val combined = (rawMatches + normalizedExtras).distinctBy { it.manga.id }
        if (combined.isEmpty()) return combined

        val bucket = mediaTypeResolver.contentTypeOf(manga.source, manga.id) ?: return combined
        return combined.filter { candidate ->
            val candidateBucket = mediaTypeResolver.contentTypeOf(candidate.manga.source, candidate.manga.id)
            // Unknown media type: keep the candidate rather than hide a real duplicate.
            candidateBucket == null || candidateBucket == bucket
        }
    }
}
