package eu.kanade.domain.manga

import eu.kanade.tachiyomi.animesource.AnimeCatalogueSource
import eu.kanade.tachiyomi.animesource.model.SAnime
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.withTimeoutOrNull
import tachiyomi.domain.manga.model.Manga

/**
 * Titles the anime's own extension reports as related: other seasons, movies and spin-offs.
 * Only the extension's list is used; the keyword search fallback of the source API is not run,
 * so opening a title costs a single extra request.
 *
 * Adapted from PR #91 with cooperative [CancellationException] propagation and blank-URL filtering.
 *
 * @return the related titles in the extension's order, or an empty list when the source doesn't
 * support them, fails or takes longer than [timeoutMs].
 */
suspend fun AnimeCatalogueSource.fetchSourceRelatedAnime(anime: SAnime, timeoutMs: Long): List<SAnime> {
    if (timeoutMs <= 0L || !supportsRelatedAnimes || disableRelatedAnimes) return emptyList()
    val fetched = try {
        withTimeoutOrNull(timeoutMs) { fetchRelatedAnimeList(anime) }
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        null
    }
    return fetched
        .orEmpty()
        .filterNot { it.url.isBlank() || it.url == anime.url }
        .distinctBy { it.url }
}

/**
 * Orders suggestions so merge-group siblings and titles reported directly by the anime extension
 * appear first in their original order and are never truncated by [defaultLimit].
 */
internal fun mergeRecommendationsWithSourceRelated(
    groupSuggestions: List<Manga>,
    relatedFromSource: List<Manga>,
    librarySuggestions: List<Manga>,
    networkSuggestions: List<Manga>,
    defaultLimit: Int,
): List<Manga> {
    val related = (groupSuggestions + relatedFromSource).distinctBy { it.id }
    val effectiveLimit = maxOf(defaultLimit, related.size)
    return (related + librarySuggestions + networkSuggestions)
        .distinctBy { it.id }
        .take(effectiveLimit)
}
