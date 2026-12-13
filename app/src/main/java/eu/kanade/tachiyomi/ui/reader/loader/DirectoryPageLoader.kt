package eu.kanade.tachiyomi.ui.reader.loader

import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationPageEditor
import tachiyomi.core.common.util.system.ImageUtil
import java.io.InputStream

/**
 * Loader used to load a chapter from a directory given on [file].
 */
internal class DirectoryPageLoader(
    val file: UniFile,
    private val renderedStreamFactory: (String, Int) -> (() -> InputStream)? = { _, _ -> null },
    private val translationLookup: ((String) -> PageTranslation?)? = null,
    private val editorFactory: ((String) -> TranslationPageEditor?)? = null,
) : PageLoader() {

    override var isLocal: Boolean = true

    override suspend fun getPages(): List<ReaderPage> {
        return file.listFiles()
            ?.filter { !it.isDirectory && ImageUtil.isImage(it.name) { it.openInputStream() } }
            ?.sortedWith { f1, f2 -> f1.name.orEmpty().compareToCaseInsensitiveNaturalOrder(f2.name.orEmpty()) }
            ?.mapIndexed { i, pageFile ->
                val name = pageFile.name.orEmpty()
                val rendered = renderedStreamFactory(name, i)
                val streamFn = { pageFile.openInputStream() }
                ReaderPage(i).apply {
                    pageKey = name
                    translation = if (rendered != null) null else translationLookup?.invoke(name)
                    lazyTranslationLoader = if (rendered != null && translationLookup != null) {
                        { translationLookup.invoke(name) }
                    } else {
                        null
                    }
                    translationEditor = editorFactory?.invoke(name)
                    translatedStream = rendered
                    renderedTranslationReady = rendered != null
                    stream = streamFn
                    status = Page.State.Ready
                }
            }
            .orEmpty()
    }
}
