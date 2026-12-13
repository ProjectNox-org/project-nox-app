package eu.kanade.tachiyomi.ui.manga.recommendations

import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.data.recommendations.RecommendationItem
import eu.kanade.tachiyomi.data.recommendations.RecommendationMediaKind
import eu.kanade.tachiyomi.data.recommendations.RecommendationProviderResult
import eu.kanade.tachiyomi.data.recommendations.RecommendationsRepository
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.novelsource.NovelSource
import eu.kanade.tachiyomi.source.INovelSource
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.update
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.source.service.SourceManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class RecommendationsViewModel(
    private val mangaId: Long,
    private val mediaKind: RecommendationMediaKind,
    private val getManga: GetManga = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    networkHelper: NetworkHelper = Injekt.get(),
) : StateScreenModel<RecommendationsViewModel.State>(State()) {

    private val repository = RecommendationsRepository(
        networkHelper = networkHelper,
        sourceManager = sourceManager,
    )
    private var loadJob: Job? = null

    data class State(
        val workTitle: String = "",
        val isLoading: Boolean = true,
        val results: List<RecommendationProviderResult> = emptyList(),
    )

    init {
        load(forceRefresh = false)
    }

    private fun mediaKindOfSource(sourceId: Long): RecommendationMediaKind {
        val src = sourceManager.getOrStub(sourceId)
        return when {
            src is AnimeSource -> RecommendationMediaKind.ANIME
            src is NovelSource || src is INovelSource -> RecommendationMediaKind.NOVEL
            else -> RecommendationMediaKind.MANGA
        }
    }

    fun load(forceRefresh: Boolean = true) {
        loadJob?.cancel()
        loadJob = screenModelScope.launchIO {
            mutableState.update { it.copy(isLoading = true) }
            val manga = runCatching { getManga.await(mangaId) }.getOrNull()
            if (manga == null) {
                mutableState.update { it.copy(isLoading = false) }
                return@launchIO
            }
            mutableState.update { it.copy(workTitle = manga.title) }

            val genres = manga.genre.orEmpty().map { it.trim().lowercase() }.filter { it.isNotEmpty() }.toSet()
            val localItems = if (genres.isNotEmpty()) {
                runCatching {
                    getLibraryManga.await()
                        .asSequence()
                        .map { it.manga }
                        .filter { it.id != manga.id && mediaKindOfSource(it.source) == mediaKind }
                        .mapNotNull { candidate ->
                            val shared = candidate.genre.orEmpty().count { it.trim().lowercase() in genres }
                            if (shared > 0) candidate to shared else null
                        }
                        .sortedByDescending { it.second }
                        .take(12)
                        .map { (candidate, _) ->
                            RecommendationItem(
                                id = "local:${candidate.id}",
                                title = candidate.title,
                                coverUrl = candidate.thumbnailUrl,
                                url = candidate.url,
                                providerName = PROVIDER_LIBRARY,
                                providerCategory = CATEGORY_LIBRARY,
                                localManga = candidate,
                            )
                        }
                        .toList()
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }

            val localSection = if (localItems.isNotEmpty()) {
                listOf(
                    RecommendationProviderResult(
                        providerId = PROVIDER_ID_LOCAL,
                        providerName = PROVIDER_LIBRARY,
                        category = CATEGORY_LIBRARY,
                        items = localItems,
                    ),
                )
            } else {
                emptyList()
            }
            if (localSection.isNotEmpty()) {
                mutableState.update { it.copy(results = localSection) }
            }

            repository.observeAll(manga, mediaKind, forceRefresh = forceRefresh).collect { remoteResults ->
                mutableState.update {
                    it.copy(
                        isLoading = true,
                        results = localSection + remoteResults,
                    )
                }
            }
            mutableState.update { it.copy(isLoading = false) }
        }
    }

    companion object {
        const val PROVIDER_ID_LOCAL = "local"
        const val PROVIDER_LIBRARY = "LIBRARY"
        const val CATEGORY_LIBRARY = "LIBRARY_GENRE"
    }
}
