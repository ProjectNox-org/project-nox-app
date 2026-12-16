package eu.kanade.tachiyomi.ui.reader.model

import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationPageEditor
import eu.kanade.translation.presentation.PreparedTranslationOverlay
import java.io.InputStream

open class ReaderPage(
    index: Int,
    url: String = "",
    imageUrl: String? = null,
    @Volatile var stream: (() -> InputStream)? = null,
    @Volatile var translation: PageTranslation? = null,
    @Volatile var preparedLiveOverlay: PreparedTranslationOverlay? = null,
    var translationEditor: TranslationPageEditor? = null,
    @Volatile var translatedStream: (() -> InputStream)? = null,
    @Volatile var renderedTranslationReady: Boolean = false,
    @Volatile var renderedVersion: Int = 0,
    var lazyTranslationLoader: (() -> PageTranslation?)? = null,
    var pageKey: String = "",
) : Page(index, url, imageUrl, null) {

    open lateinit var chapter: ReaderChapter
}
