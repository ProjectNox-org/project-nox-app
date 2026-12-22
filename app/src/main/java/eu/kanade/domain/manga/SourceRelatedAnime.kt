package eu.kanade.domain.manga

import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Titles the anime's own extension reports as related: other seasons, movies and spin-offs.
 * Only the extension's list is used; the keyword search fallback of the source API is not run,
 * so opening a title costs a single extra request.
 *
 * @return the related titles in the extension's order, or an empty list when the source doesn't
 * support them, fails or takes longer than [timeoutMs].
 */
suspend fun AnimeCatalogueSource.fetchSourceRelatedAnime(anime: SAnime, timeoutMs: Long): List<SAnime> {
    if (!supportsRelatedAnimes || disableRelatedAnimes) return emptyList()
    return runCatching {
        withTimeoutOrNull(timeoutMs) { fetchRelatedAnimeList(anime) }
    }
        .getOrNull()
        .orEmpty()
        .filterNot { it.url == anime.url }
        .distinctBy { it.url }
}
