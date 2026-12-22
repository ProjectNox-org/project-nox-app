package eu.kanade.tachiyomi.ui.reader.loader

import android.content.Context
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import kotlinx.coroutines.CoroutineScope
import mihon.core.archive.archiveReader
import mihon.core.archive.epubReader
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.loader_not_implemented_error
import tachiyomi.i18n.page_list_empty_error
import tachiyomi.i18n.source_not_installed
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/**
 * Loader used to retrieve the [PageLoader] for a given chapter.
 */
class ChapterLoader(
    private val context: Context,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val manga: Manga,
    private val source: Source,
    private val canLoadAhead: () -> Boolean = { true },
) {

    /**
     * Assigns the chapter's page loader and loads the its pages. Returns immediately if the chapter
     * is already loaded.
     */
    suspend fun loadChapter(chapter: ReaderChapter) {
        if (chapterIsReady(chapter)) {
            return
        }

        chapter.state = ReaderChapter.State.Loading
        withIOContext {
            logcat { "Loading pages for ${chapter.chapter.name}" }
            try {
                val loader = getPageLoader(chapter)
                chapter.pageLoader = loader

                val pages = loader.getPages()
                    .onEach { it.chapter = chapter }

                if (pages.isEmpty()) {
                    throw Exception(context.stringResource(MR.strings.page_list_empty_error))
                }

                // If the chapter is partially read, set the starting page to the last the user read
                // otherwise use the requested page.
                if (!chapter.chapter.read) {
                    chapter.requestedPage = chapter.chapter.last_page_read
                }

                chapter.state = ReaderChapter.State.Loaded(pages)
            } catch (e: Throwable) {
                chapter.state = ReaderChapter.State.Error(e)
                throw e
            }
        }
    }

    /**
     * Checks [chapter] to be loaded based on present pages and loader in addition to state.
     */
    private fun chapterIsReady(chapter: ReaderChapter): Boolean {
        return chapter.state is ReaderChapter.State.Loaded && chapter.pageLoader != null
    }

    /**
     * Returns the page loader to use for this [chapter].
     */
    private fun getPageLoader(chapter: ReaderChapter): PageLoader {
        val dbChapter = chapter.chapter
        val isDownloaded = downloadManager.isChapterDownloaded(
            dbChapter.name,
            dbChapter.scanlator,
            dbChapter.url,
            manga.title,
            manga.source,
            skipCache = true,
        )
        return when {
            isDownloaded -> DownloadPageLoader(
                chapter,
                manga,
                source,
                downloadManager,
                downloadProvider,
            )
            source is LocalSource -> source.getFormat(chapter.chapter).let { format ->
                val translationManager = Injekt.get<eu.kanade.translation.TranslationManager>()
                val renderedLookup = translationManager.createRenderedPageLookup(
                    chapterName = dbChapter.name,
                    chapterScanlator = dbChapter.scanlator,
                    mangaTitle = manga.title,
                    source = source,
                )
                val lazyTranslations by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
                    translationManager.getChapterTranslation(
                        chapterName = dbChapter.name,
                        scanlator = dbChapter.scanlator,
                        title = manga.title,
                        source = source,
                    )
                }
                val editorFactory: (String) -> eu.kanade.translation.model.TranslationPageEditor? = { key ->
                    translationManager.createPageEditor(
                        chapterName = dbChapter.name,
                        scanlator = dbChapter.scanlator,
                        mangaTitle = manga.title,
                        source = source,
                        pageKey = key,
                    )
                }
                when (format) {
                    is Format.Directory -> DirectoryPageLoader(
                        file = format.file,
                        renderedStreamFactory = renderedLookup,
                        translationLookup = { key -> lazyTranslations[key] },
                        editorFactory = editorFactory,
                    )
                    is Format.Archive -> ArchivePageLoader(
                        reader = format.file.archiveReader(context),
                        translations = emptyMap(),
                        editorFactory = editorFactory,
                        renderedStreamFactory = renderedLookup,
                        translationLookup = { key -> lazyTranslations[key] },
                    )
                    is Format.Epub -> EpubPageLoader(format.file.epubReader(context))
                    is Format.Pdf -> PdfPageLoader(context, format.file)
                }
            }
            source is HttpSource -> HttpPageLoader(chapter, source, canLoadAhead = canLoadAhead)
            source is StubSource -> error(context.stringResource(MR.strings.source_not_installed, source.toString()))
            else -> error(context.stringResource(MR.strings.loader_not_implemented_error))
        }
    }
}
