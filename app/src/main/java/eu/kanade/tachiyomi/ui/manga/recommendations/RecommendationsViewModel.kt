package eu.kanade.tachiyomi.ui.manga.recommendations

import cafe.adriel.voyager.core.model.StateScreenModel
import cafe.adriel.voyager.core.model.screenModelScope
import eu.kanade.tachiyomi.data.recommendations.RecommendationItem
import eu.kanade.tachiyomi.data.recommendations.RecommendationMediaKind
import eu.kanade.tachiyomi.data.recommendations.RecommendationProviderResult
import eu.kanade.tachiyomi.data.recommendations.RecommendationsRepository
import eu.kanade.tachiyomi.network.NetworkHelper
import kotlinx.coroutines.flow.update
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class RecommendationsViewModel(
    private val mangaId: Long,
    private val mediaKind: RecommendationMediaKind,
    private val getManga: GetManga = Injekt.get(),
    private val getLibraryManga: GetLibraryManga = Injekt.get(),
    networkHelper: NetworkHelper = Injekt.get(),
) : StateScreenModel<RecommendationsViewModel.State>(State()) {

    private val repository = RecommendationsRepository(networkHelper = networkHelper)

    data class State(
        val workTitle: String = "",
        val isLoading: Boolean = true,
        val results: List<RecommendationProviderResult> = emptyList(),
    )

    init {
        load(forceRefresh = false)
    }

    fun load(forceRefresh: Boolean = true) {
        screenModelScope.launchIO {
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
                        .filter { it.id != manga.id }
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
                                providerName = "Biblioteca",
                                providerCategory = "Semelhantes na sua biblioteca",
                                localManga = candidate,
                            )
                        }
                        .toList()
                }.getOrDefault(emptyList())
            } else {
                emptyList()
            }

            val remoteResults = repository.fetchAll(manga, mediaKind, forceRefresh = forceRefresh)
            val combined = buildList {
                if (localItems.isNotEmpty()) {
                    add(
                        RecommendationProviderResult(
                            providerId = "local",
                            providerName = "Na sua biblioteca",
                            category = "Semelhantes por gênero",
                            items = localItems,
                        ),
                    )
                }
                addAll(remoteResults)
            }
            mutableState.update {
                it.copy(
                    isLoading = false,
                    results = combined,
                )
            }
        }
    }
}
