package eu.kanade.tachiyomi.util

import android.content.Context
import coil3.SingletonImageLoader
import coil3.memory.MemoryCache
import eu.kanade.domain.manga.interactor.UpdateManga
import eu.kanade.domain.manga.model.toSManga
import eu.kanade.tachiyomi.data.cache.CoverCache
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.manga.model.MangaUpdate
import tachiyomi.source.local.LocalAnimeSource
import tachiyomi.source.local.image.LocalAnimeCoverManager
import tachiyomi.source.local.image.LocalCoverManager
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.InputStream
import kotlin.time.Clock

fun Manga.removeCovers(coverCache: CoverCache = Injekt.get()): Manga {
    if (isLocal()) return this
    return if (coverCache.deleteFromCache(this, true) > 0) {
        copy(coverLastModified = Clock.System.now().toEpochMilliseconds())
    } else {
        this
    }
}

suspend fun Manga.editCover(
    coverManager: LocalCoverManager,
    stream: InputStream,
    updateManga: UpdateManga = Injekt.get(),
    coverCache: CoverCache = Injekt.get(),
    appContext: Context? = null,
) {
    if (!isLocal()) {
        coverCache.setCustomCoverToCache(this, stream)
        check(updateManga.awaitUpdateCoverLastModified(id))
        evictCoverFromCoil(appContext, newThumbnailUrl = thumbnailUrl)
        return
    }
    val file = if (source == LocalAnimeSource.ID) {
        Injekt.get<LocalAnimeCoverManager>().update(url, stream)
    } else {
        coverManager.update(toSManga(), stream)
    }
    val newThumbUrl = checkNotNull(file) { "Failed to update local cover" }.uri.toString()
    val update = MangaUpdate(
        id = id,
        thumbnailUrl = newThumbUrl,
        coverLastModified = Clock.System.now().toEpochMilliseconds(),
    )
    check(updateManga.await(update))
    evictCoverFromCoil(appContext, newThumbnailUrl = newThumbUrl)
}

private fun Manga.evictCoverFromCoil(
    appContext: Context?,
    newThumbnailUrl: String?,
) {
    val ctx = appContext ?: runCatching { Injekt.get<android.app.Application>() }.getOrNull() ?: return
    runCatching {
        val loader = SingletonImageLoader.get(ctx)
        loader.memoryCache?.remove(MemoryCache.Key("$id;$coverLastModified"))
        thumbnailUrl?.let { oldUrl ->
            loader.memoryCache?.remove(MemoryCache.Key("$oldUrl;$coverLastModified"))
            loader.diskCache?.remove(oldUrl)
        }
        newThumbnailUrl?.let { newUrl ->
            loader.diskCache?.remove(newUrl)
        }
    }
}
