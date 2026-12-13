package eu.kanade.tachiyomi.ui.reader.loader

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationPageEditor
import mihon.core.archive.ArchiveReader
import tachiyomi.core.common.util.system.ImageUtil
import java.io.InputStream

/**
 * Loader used to load a chapter from an archive file.
 */
internal class ArchivePageLoader(
    private val reader: ArchiveReader,
    private val translations: Map<String, PageTranslation>,
    private val editorFactory: (String) -> TranslationPageEditor? = { null },
    private val renderedStreamFactory: (String, Int) -> (() -> InputStream)? = { _, _ -> null },
    private val translationLookup: ((String) -> PageTranslation?)? = null,
) : PageLoader() {
    override var isLocal: Boolean = true

    override suspend fun getPages(): List<ReaderPage> = reader.useEntries { entries ->
        entries
            .filter { it.isFile && ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! } }
            .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
            .mapIndexed { i, entry ->
                val rendered = renderedStreamFactory(entry.name, i)
                val initialTranslation = if (rendered != null) null else (translations[entry.name] ?: translationLookup?.invoke(entry.name))
                ReaderPage(i).apply {
                    pageKey = entry.name
                    translation = initialTranslation
                    lazyTranslationLoader = if (rendered != null) {
                        { translations[entry.name] ?: translationLookup?.invoke(entry.name) }
                    } else {
                        null
                    }
                    translationEditor = editorFactory(entry.name)
                    translatedStream = rendered
                    renderedTranslationReady = rendered != null
                    stream = { reader.getInputStream(entry.name)!! }
                    status = Page.State.Ready
                }
            }
            .toList()
    }

    override suspend fun loadPage(page: ReaderPage) {
        check(!isRecycled)
    }

    override fun recycle() {
        super.recycle()
        reader.close()
    }
}
