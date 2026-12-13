package eu.kanade.tachiyomi.ui.reader.loader

import android.app.Application
import android.net.Uri
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.data.database.models.toDomainChapter
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.model.PageTranslation
import mihon.core.archive.archiveReader
import tachiyomi.domain.manga.model.Manga
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy

/**
 * Loader used to load a chapter from the downloaded chapters.
 */
internal class DownloadPageLoader(
    private val chapter: ReaderChapter,
    private val manga: Manga,
    private val source: Source,
    private val downloadManager: DownloadManager,
    private val downloadProvider: DownloadProvider,
    private val translationManager: TranslationManager = Injekt.get(),
) : PageLoader() {

    private val context: Application by injectLazy()

    private var archivePageLoader: ArchivePageLoader? = null

    override var isLocal: Boolean = true

    override suspend fun getPages(): List<ReaderPage> {
        val dbChapter = chapter.chapter
        val chapterPath = downloadProvider.findChapterDir(
            dbChapter.name,
            dbChapter.scanlator,
            dbChapter.url,
            manga.title,
            source,
        )
        val canEditTranslations = true
        val renderedPageLookup = translationManager.createRenderedPageLookup(
            chapterName = chapter.chapter.name,
            chapterScanlator = chapter.chapter.scanlator,
            mangaTitle = manga.title,
            source = source,
        )
        // Skip eager translations.json parsing when pages already have pre-rendered WebP images on disk.
        val lazyTranslations: Map<String, PageTranslation> by lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            translationManager.getChapterTranslation(
                chapter.chapter.name,
                chapter.chapter.scanlator,
                manga.title,
                source,
            )
        }
        return if (chapterPath?.isFile == true) {
            getPagesFromArchive(
                file = chapterPath,
                canEditTranslations = canEditTranslations,
                renderedPageLookup = renderedPageLookup,
                translationLookup = { key -> lazyTranslations[key] },
            )
        } else {
            getPagesFromDirectory(
                canEditTranslations = canEditTranslations,
                renderedPageLookup = renderedPageLookup,
                translationLookup = { key -> lazyTranslations[key] },
            )
        }
    }

    override fun recycle() {
        super.recycle()
        archivePageLoader?.recycle()
    }

    private suspend fun getPagesFromArchive(
        file: UniFile,
        canEditTranslations: Boolean,
        renderedPageLookup: (pageKey: String, pageIndex: Int) -> (() -> java.io.InputStream)?,
        translationLookup: (pageKey: String) -> PageTranslation?,
    ): List<ReaderPage> {
        val loader = ArchivePageLoader(
            reader = file.archiveReader(context),
            translations = emptyMap(),
            editorFactory = if (canEditTranslations) ::createPageEditor else { _ -> null },
            renderedStreamFactory = renderedPageLookup,
            translationLookup = translationLookup,
        ).also { archivePageLoader = it }
        return loader.getPages()
    }

    private fun getPagesFromDirectory(
        canEditTranslations: Boolean,
        renderedPageLookup: (pageKey: String, pageIndex: Int) -> (() -> java.io.InputStream)?,
        translationLookup: (pageKey: String) -> PageTranslation?,
    ): List<ReaderPage> {
        val pages = downloadManager.buildPageList(source, manga, chapter.chapter.toDomainChapter()!!)
        return pages.map { (fileName, page) ->
            val rendered = renderedPageLookup(fileName, page.index)
            ReaderPage(
                index = page.index,
                url = page.url,
                imageUrl = page.imageUrl,
                stream = { context.contentResolver.openInputStream(page.uri ?: Uri.EMPTY)!! },
            ).apply {
                pageKey = fileName
                translation = if (rendered != null) null else translationLookup(fileName)
                lazyTranslationLoader = if (rendered != null) {
                    { translationLookup(fileName) }
                } else {
                    null
                }
                translationEditor = if (canEditTranslations) createPageEditor(fileName) else null
                translatedStream = rendered
                renderedTranslationReady = rendered != null
                status = Page.State.Ready
            }
        }
    }

    private fun createPageEditor(fileName: String) = translationManager.createPageEditor(
        chapterName = chapter.chapter.name,
        scanlator = chapter.chapter.scanlator,
        mangaTitle = manga.title,
        source = source,
        pageKey = fileName,
    )

    override suspend fun loadPage(page: ReaderPage) {
        archivePageLoader?.loadPage(page)
    }
}
