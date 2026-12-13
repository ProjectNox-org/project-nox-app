package eu.kanade.tachiyomi.data.recommendations

import androidx.collection.LruCache
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.last
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.service.TitleNormalizer
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Coordinates Komikku-ported recommendation providers (AniList, MyAnimeList, MangaUpdates)
 * concurrently with progressive emission, strict media-type isolation, confident title
 * verification, timeouts, and bounded TTL caching (even when the work is not favorited).
 */
class RecommendationsRepository(
    networkHelper: NetworkHelper = Injekt.get(),
    private val trackerManager: TrackerManager = Injekt.get(),
    private val getTracks: GetTracks = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    private val sourceManager: SourceManager? = runCatching { Injekt.get<SourceManager>() }.getOrNull(),
    private val aniList: AniListRecommendationProvider = AniListRecommendationProvider(networkHelper.client),
    private val myAnimeList: MyAnimeListRecommendationProvider = MyAnimeListRecommendationProvider(networkHelper.client),
    private val mangaUpdates: MangaUpdatesRecommendationProvider = MangaUpdatesRecommendationProvider(networkHelper.client),
) {

    private data class CachedEntry(
        val timestampMs: Long,
        val isEmpty: Boolean,
        val results: List<RecommendationProviderResult>,
    )

    private fun mediaKindOfSource(sourceId: Long): RecommendationMediaKind {
        val src = sourceManager?.getOrStub(sourceId)
        return when {
            src is eu.kanade.tachiyomi.animesource.AnimeSource -> RecommendationMediaKind.ANIME
            src is eu.kanade.tachiyomi.novelsource.NovelSource ||
                src is eu.kanade.tachiyomi.source.INovelSource -> RecommendationMediaKind.NOVEL
            else -> RecommendationMediaKind.MANGA
        }
    }

    internal fun buildCacheKey(
        manga: Manga,
        mediaKind: RecommendationMediaKind,
        aniListId: Long?,
        malId: Long?,
        muId: Long?,
    ): String {
        val normOg = TitleNormalizer.normalizeForDuplicate(manga.ogTitle)
        val normTitle = TitleNormalizer.normalizeForDuplicate(manga.title)
        return "${mediaKind.name}:${manga.id}:${aniListId ?: 0L}:${malId ?: 0L}:${muId ?: 0L}:$normOg:$normTitle"
    }

    fun observeAll(
        manga: Manga,
        mediaKind: RecommendationMediaKind,
        forceRefresh: Boolean = false,
    ): Flow<List<RecommendationProviderResult>> = channelFlow {
        val tracks = runCatching { getTracks.await(manga.id) }.getOrDefault(emptyList())
        val aniListId = tracks.firstOrNull { it.trackerId == trackerManager.aniList.id }?.remoteId
        val malId = tracks.firstOrNull { it.trackerId == trackerManager.myAnimeList.id }?.remoteId
        val muId = tracks.firstOrNull { it.trackerId == trackerManager.mangaUpdates.id }?.remoteId

        val key = buildCacheKey(manga, mediaKind, aniListId, malId, muId)
        if (!forceRefresh) {
            sharedCache.get(key)?.let { cached ->
                val ttl = if (cached.isEmpty) EMPTY_CACHE_TTL_MS else HIT_CACHE_TTL_MS
                if (System.currentTimeMillis() - cached.timestampMs <= ttl) {
                    send(cached.results)
                    return@channelFlow
                }
            }
        }

        val candidateQueries = RecommendationTitleMatcher.extractCandidateQueries(manga)
        if (candidateQueries.isEmpty() && aniListId == null && malId == null && muId == null) {
            send(emptyList())
            return@channelFlow
        }

        val libraryIndex: Map<String, LibraryManga> = runCatching {
            getLibraryManga.await()
                .asSequence()
                .filter { entry -> sourceManager == null || mediaKindOfSource(entry.manga.source) == mediaKind }
                .associateBy { TitleNormalizer.normalizeForDuplicate(it.manga.title) }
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

        val collected = LinkedHashMap<String, RecommendationProviderResult>()
        val updates = Channel<List<RecommendationProviderResult>>(Channel.UNLIMITED)

        fun sortedSnapshot(): List<RecommendationProviderResult> =
            collected.values.sortedWith(
                compareBy<RecommendationProviderResult> { it.items.isEmpty() }
                    .thenBy { it.providerName },
            )

        coroutineScope {
            val emitterJob = launch {
                for (batch in updates) {
                    batch.forEach { r -> collected[r.providerId] = r }
                    send(sortedSnapshot())
                }
            }

            val jobs: List<Deferred<Unit>> = listOfNotNull(
                async {
                    val res = runCatching {
                        withTimeout(PROVIDER_TIMEOUT_MS) {
                            aniList.fetch(candidateQueries, mediaKind, aniListId)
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
                                errorMessage = err.message ?: "AniList error",
                            )
                        },
                    )
                    updates.send(listOf(res))
                },
                async {
                    val res = runCatching {
                        withTimeout(PROVIDER_TIMEOUT_MS) {
                            myAnimeList.fetch(candidateQueries, mediaKind, malId)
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
                                errorMessage = err.message ?: "MyAnimeList error",
                            )
                        },
                    )
                    updates.send(listOf(res))
                },
                if (mediaKind != RecommendationMediaKind.ANIME) {
                    async {
                        val batch = runCatching {
                            withTimeout(PROVIDER_TIMEOUT_MS) {
                                mangaUpdates.fetch(candidateQueries, muId)
                            }
                        }.fold(
                            onSuccess = { split ->
                                listOf(
                                    RecommendationProviderResult(
                                        providerId = "mu_community",
                                        providerName = "${MangaUpdatesRecommendationProvider.PROVIDER_NAME} · ${MangaUpdatesRecommendationProvider.CATEGORY_COMMUNITY}",
                                        category = MangaUpdatesRecommendationProvider.CATEGORY_COMMUNITY,
                                        items = attachLocalMatches(split.community),
                                    ),
                                    RecommendationProviderResult(
                                        providerId = "mu_similar",
                                        providerName = "${MangaUpdatesRecommendationProvider.PROVIDER_NAME} · ${MangaUpdatesRecommendationProvider.CATEGORY_SIMILAR}",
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
                                        errorMessage = err.message ?: "MangaUpdates error",
                                    ),
                                )
                            },
                        )
                        updates.send(batch)
                    }
                } else {
                    null
                },
            )

            jobs.awaitAll()
            updates.close()
            emitterJob.join()
        }

        val finalList = sortedSnapshot()
        val hasItems = finalList.any { it.items.isNotEmpty() }
        val hasErrors = finalList.any { it.errorMessage != null }
        if (hasItems || !hasErrors) {
            sharedCache.put(
                key,
                CachedEntry(
                    timestampMs = System.currentTimeMillis(),
                    isEmpty = !hasItems,
                    results = finalList,
                ),
            )
        }
    }

    suspend fun fetchAll(
        manga: Manga,
        mediaKind: RecommendationMediaKind,
        forceRefresh: Boolean = false,
    ): List<RecommendationProviderResult> = observeAll(manga, mediaKind, forceRefresh).last()

    companion object {
        private const val PROVIDER_TIMEOUT_MS = 5_500L
        private const val HIT_CACHE_TTL_MS = 30L * 60_000L
        private const val EMPTY_CACHE_TTL_MS = 3L * 60_000L
        private val sharedCache = object : LruCache<String, CachedEntry>(128) {}

        fun clearCache() {
            sharedCache.evictAll()
        }
    }
}
