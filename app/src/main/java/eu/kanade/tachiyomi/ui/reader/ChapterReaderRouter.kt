package eu.kanade.tachiyomi.ui.reader

import android.content.Context
import android.content.Intent
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.source.INovelSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.ui.player.PlayerActivity
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.source.local.LocalSource

/**
 * Shared reader routing helper so Manga, Anime, Novel, Local PDF, and Reflowable EPUB
 * chapters consistently launch their matching viewer from Library, Manga, Updates, and History.
 */
object ChapterReaderRouter {

    fun isLocalReflowableEpub(chapterUrl: String): Boolean {
        return chapterUrl.contains(LocalSource.EPUB_CHAPTER_ANCHOR, ignoreCase = true)
    }

    fun isNovelOrReflowableEpub(source: Source?, chapterUrl: String): Boolean {
        return source is INovelSource ||
            isLocalReflowableEpub(chapterUrl) ||
            (source is LocalSource && LocalSource.isLocalTextChapter(chapterUrl))
    }

    fun newReaderIntent(
        context: Context,
        manga: Manga?,
        chapter: Chapter,
        source: Source?,
        isAnimeOverride: Boolean = false,
    ): Intent {
        val mangaId = chapter.mangaId.takeIf { it > 0L } ?: manga?.id ?: -1L
        return when {
            isNovelOrReflowableEpub(source, chapter.url) ->
                NovelReaderActivity.newIntent(context, mangaId, chapter.id)
            source is AnimeSource || isAnimeOverride ->
                PlayerActivity.newIntent(context, mangaId, chapter.id)
            else ->
                ReaderActivity.newIntent(context, mangaId, chapter.id)
        }
    }
}
