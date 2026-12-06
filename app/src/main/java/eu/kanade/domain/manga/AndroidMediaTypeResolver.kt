package eu.kanade.domain.manga

import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.source.INovelSource
import tachiyomi.domain.manga.repository.EntryMediaTypeRepository
import tachiyomi.domain.manga.service.MediaTypeResolver
import tachiyomi.domain.merge.model.ContentType
import tachiyomi.domain.source.service.SourceManager

class AndroidMediaTypeResolver(
    private val sourceManager: SourceManager,
    private val entryMediaTypeRepository: EntryMediaTypeRepository,
) : MediaTypeResolver {

    override suspend fun contentTypeOf(sourceId: Long, mangaId: Long): ContentType? {
        val source = sourceManager.get(sourceId)
            ?: return entryMediaTypeRepository.get(mangaId)
        return when {
            source is AnimeSource -> ContentType.ANIME
            source is INovelSource -> ContentType.NOVEL
            else -> ContentType.MANGA
        }
    }
}
