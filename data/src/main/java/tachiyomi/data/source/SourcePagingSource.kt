package tachiyomi.data.source

import androidx.paging.PagingState
import eu.kanade.tachiyomi.network.ExtensionCompatibilityException
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.TimeoutCancellationException
import logcat.LogPriority
import mihon.domain.manga.model.toDomainManga
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.interactor.NetworkToLocalManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.repository.SourcePagingSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class SourceSearchPagingSource(
    source: Source,
    private val query: String,
    private val filters: FilterList,
) : BaseSourcePagingSource(source) {
    override suspend fun requestNextPage(currentPage: Int): MangasPage {
        return kotlinx.coroutines.withTimeout(30_000L) {
            if (source is eu.kanade.tachiyomi.animesource.AnimeCatalogueSource) {
                val animeFilters = filters as? eu.kanade.tachiyomi.animesource.model.AnimeFilterList
                    ?: source.getFilterList()
                source.getSearchAnime(currentPage, query, animeFilters)
            } else {
                source.getSearchManga(currentPage, query, filters)
            }
        }
    }
}

class SourcePopularPagingSource(source: Source) : BaseSourcePagingSource(source) {
    override suspend fun requestNextPage(currentPage: Int): MangasPage {
        return kotlinx.coroutines.withTimeout(30_000L) {
            if (source is eu.kanade.tachiyomi.animesource.AnimeCatalogueSource) {
                source.getPopularAnime(currentPage)
            } else {
                source.getPopularManga(currentPage)
            }
        }
    }
}

class SourceLatestPagingSource(source: Source) : BaseSourcePagingSource(source) {
    override suspend fun requestNextPage(currentPage: Int): MangasPage {
        if (!source.supportsLatest) {
            throw UnsupportedOperationException("Esta fonte não suporta atualizações recentes")
        }
        return kotlinx.coroutines.withTimeout(30_000L) {
            source.getLatestUpdates(currentPage)
        }
    }
}

abstract class BaseSourcePagingSource(
    protected val source: Source,
    private val networkToLocalManga: NetworkToLocalManga = Injekt.get(),
) : SourcePagingSource() {

    private val seenManga = hashSetOf<String>()

    abstract suspend fun requestNextPage(currentPage: Int): MangasPage

    override suspend fun load(params: LoadParams<Long>): LoadResult<Long, Manga> {
        val page = params.key ?: 1
        val t0 = System.nanoTime()

        return try {
            val mangasPage = withIOContext {
                requestNextPage(page.toInt())
            }
            if (mangasPage.mangas.isEmpty()) {
                if (page > 1L) {
                    return LoadResult.Page(
                        data = emptyList(),
                        prevKey = null,
                        nextKey = null,
                    )
                }
                throw NoResultsException()
            }
            val tFetchMs = (System.nanoTime() - t0) / 1_000_000L

            val tDbStart = System.nanoTime()
            val manga = mangasPage.mangas
                .map { it.toDomainManga(source.id) }
                .filter { it.url.isNotBlank() && seenManga.add(it.url) }
                .let { networkToLocalManga(it) }
            val tDbMs = (System.nanoTime() - tDbStart) / 1_000_000L
            val tTotalMs = (System.nanoTime() - t0) / 1_000_000L
            logcat(LogPriority.INFO) {
                "[NoxPerf][SourcePaging] source=${source.id} (${source.name}) page=$page count=${manga.size} hasNext=${mangasPage.hasNextPage} fetch=${tFetchMs}ms db=${tDbMs}ms total=${tTotalMs}ms"
            }

            LoadResult.Page(
                data = manga,
                prevKey = null,
                // Stop pagination when a page yields zero new unique items to prevent infinite loops.
                nextKey = if (mangasPage.hasNextPage && manga.isNotEmpty()) page + 1 else null,
            )
        } catch (e: CancellationException) {
            if (e is TimeoutCancellationException) {
                val tTotalMs = (System.nanoTime() - t0) / 1_000_000L
                logcat(LogPriority.INFO) {
                    "[NoxPerf][SourcePaging] source=${source.id} (${source.name}) page=$page error=TimeoutCancellationException total=${tTotalMs}ms"
                }
                return LoadResult.Error(e)
            }
            throw e
        } catch (e: VirtualMachineError) {
            throw e
        } catch (e: LinkageError) {
            val tTotalMs = (System.nanoTime() - t0) / 1_000_000L
            logcat(LogPriority.ERROR, e) {
                "[Issue93][SourcePaging] source=${source.id} (${source.name}) page=$page incompatible=${e::class.simpleName} total=${tTotalMs}ms"
            }
            LoadResult.Error(ExtensionCompatibilityException(source.name, e))
        } catch (e: Throwable) {
            val tTotalMs = (System.nanoTime() - t0) / 1_000_000L
            logcat(LogPriority.INFO) {
                "[NoxPerf][SourcePaging] source=${source.id} (${source.name}) page=$page error=${e::class.simpleName} total=${tTotalMs}ms"
            }
            LoadResult.Error(e)
        }
    }

    override fun getRefreshKey(state: PagingState<Long, Manga>): Long? {
        return state.anchorPosition?.let { anchorPosition ->
            val anchorPage = state.closestPageToPosition(anchorPosition)
            anchorPage?.prevKey ?: anchorPage?.nextKey
        }
    }
}

class NoResultsException : Exception()
