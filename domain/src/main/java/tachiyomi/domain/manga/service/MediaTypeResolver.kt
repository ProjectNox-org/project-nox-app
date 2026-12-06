package tachiyomi.domain.manga.service

import tachiyomi.domain.merge.model.ContentType

/**
 * Tells which media family a source belongs to, so duplicate detection never compares a manga with
 * an anime or a novel that only share a title.
 *
 * The decision needs the live source types, which live outside this module, so the app implements
 * it and the domain only depends on this contract.
 */
interface MediaTypeResolver {
    /**
     * Returns the media type of [sourceId], or of the stored entry when the source is uninstalled.
     * `null` means unknown, and callers must treat it as "same media" to avoid hiding duplicates.
     */
    suspend fun contentTypeOf(sourceId: Long, mangaId: Long): ContentType?
}
