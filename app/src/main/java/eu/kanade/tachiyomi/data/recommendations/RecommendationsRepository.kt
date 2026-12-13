package eu.kanade.tachiyomi.data.recommendations

import androidx.collection.LruCache
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.async
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.withTimeout
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.service.TitleNormalizer
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Coordinates Komikku-ported recommendation providers (AniList, MyAnimeList, MangaUpdates)
 * concurrently with timeouts and bounded caching, working even when the work is not favorited.
 */
class RecommendationsRepository(
    networkHelper: NetworkHelper = Injekt.get(),
    private val trackerManager: TrackerManager = Injekt.get(),
    private val getTracks: GetTracks = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
) {

    private val aniList = AniListRecommendationProvider(networkHelper.client)
    private val myAnimeList = MyAnimeListRecommendationProvider(networkHelper.client)
    private val mangaUpdates = MangaUpdatesRecommendationProvider(networkHelper.client)

    suspend fun fetchAll(
        manga: Manga,
        mediaKind: RecommendationMediaKind,
        forceRefresh: Boolean = false,
    ): List<RecommendationProviderResult> {
        val key = "${mediaKind.name}:${manga.id}:${TitleNormalizer.normalizeForDuplicate(manga.ogTitle)}"
        if (!forceRefresh) {
            sharedCache.get(key)?.let { return it }
        }

        val tracks = runCatching { getTracks.await(manga.id) }.getOrDefault(emptyList())
        val aniListId = tracks.firstOrNull { it.trackerId == trackerManager.aniList.id }?.remoteId
        val malId = tracks.firstOrNull { it.trackerId == trackerManager.myAnimeList.id }?.remoteId
        val muId = tracks.firstOrNull { it.trackerId == trackerManager.mangaUpdates.id }?.remoteId

        val libraryIndex: Map<String, LibraryManga> = runCatching {
            getLibraryManga.await().associateBy { TitleNormalizer.normalizeForDuplicate(it.manga.title) }
        }.getOrDefault(emptyMap())

        fun attachLocalMatches(items: List<RecommendationItem>): List<RecommendationItem> {
            if (libraryIndex.isEmpty()) return items
            return items.map { item ->
                val norm = TitleNormalizer.normalizeForDuplicate(item.title)
                val matched = libraryIndex[norm]?.manga
                if (matched != null && matched.id != manga.id) {
                    item.copy(localManga = matched)
                } else {
                    item
                }
            }
        }

        val results = supervisorScope {
            val aniDeferred = async {
                runCatching {
                    withTimeout(PROVIDER_TIMEOUT_MS) {
                        aniList.fetch(manga.ogTitle, mediaKind, aniListId)
                    }
                }.fold(
                    onSuccess = {
                        RecommendationProviderResult(
                            providerId = AniListRecommendationProvider.PROVIDER_ID,
                            providerName = AniListRecommendationProvider.PROVIDER_NAME,
                            category = AniListRecommendationProvider.CATEGORY_COMMUNITY,
                            items = attachLocalMatches(it),
                        )
                    },
                    onFailure = { err ->
                        RecommendationProviderResult(
                            providerId = AniListRecommendationProvider.PROVIDER_ID,
                            providerName = AniListRecommendationProvider.PROVIDER_NAME,
                            category = AniListRecommendationProvider.CATEGORY_COMMUNITY,
                            errorMessage = err.message ?: "Falha ao consultar AniList",
                        )
                    },
                )
            }

            val malDeferred = async {
                runCatching {
                    withTimeout(PROVIDER_TIMEOUT_MS) {
                        myAnimeList.fetch(manga.ogTitle, mediaKind, malId)
                    }
                }.fold(
                    onSuccess = {
                        RecommendationProviderResult(
                            providerId = MyAnimeListRecommendationProvider.PROVIDER_ID,
                            providerName = MyAnimeListRecommendationProvider.PROVIDER_NAME,
                            category = MyAnimeListRecommendationProvider.CATEGORY_COMMUNITY,
                            items = attachLocalMatches(it),
                        )
                    },
                    onFailure = { err ->
                        RecommendationProviderResult(
                            providerId = MyAnimeListRecommendationProvider.PROVIDER_ID,
                            providerName = MyAnimeListRecommendationProvider.PROVIDER_NAME,
                            category = MyAnimeListRecommendationProvider.CATEGORY_COMMUNITY,
                            errorMessage = err.message ?: "Falha ao consultar MyAnimeList",
                        )
                    },
                )
            }

            val muDeferred = if (mediaKind != RecommendationMediaKind.ANIME) {
                async {
                    runCatching {
                        withTimeout(PROVIDER_TIMEOUT_MS) {
                            mangaUpdates.fetch(manga.ogTitle, muId)
                        }
                    }.fold(
                        onSuccess = { split ->
                            listOf(
                                RecommendationProviderResult(
                                    providerId = "mu_community",
                                    providerName = "${MangaUpdatesRecommendationProvider.PROVIDER_NAME} · Comunidade",
                                    category = MangaUpdatesRecommendationProvider.CATEGORY_COMMUNITY,
                                    items = attachLocalMatches(split.community),
                                ),
                                RecommendationProviderResult(
                                    providerId = "mu_similar",
                                    providerName = "${MangaUpdatesRecommendationProvider.PROVIDER_NAME} · Similares",
                                    category = MangaUpdatesRecommendationProvider.CATEGORY_SIMILAR,
                                    items = attachLocalMatches(split.similar),
                                ),
                            )
                        },
                        onFailure = { err ->
                            listOf(
                                RecommendationProviderResult(
                                    providerId = "mu_community",
                                    providerName = MangaUpdatesRecommendationProvider.PROVIDER_NAME,
                                    category = MangaUpdatesRecommendationProvider.CATEGORY_COMMUNITY,
                                    errorMessage = err.message ?: "Falha ao consultar MangaUpdates",
                                ),
                            )
                        },
                    )
                }
            } else {
                null
            }

            buildList {
                add(aniDeferred.await())
                add(malDeferred.await())
                if (muDeferred != null) {
                    addAll(muDeferred.await())
                }
            }
        }

        if (results.any { it.items.isNotEmpty() }) {
            sharedCache.put(key, results)
        }
        return results
    }

    companion object {
        private const val PROVIDER_TIMEOUT_MS = 8_000L
        private val sharedCache = object : LruCache<String, List<RecommendationProviderResult>>(48) {}

        fun clearCache() {
            sharedCache.evictAll()
        }
    }
}
