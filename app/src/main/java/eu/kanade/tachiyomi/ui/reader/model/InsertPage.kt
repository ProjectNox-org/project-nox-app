package eu.kanade.tachiyomi.ui.reader.model

class InsertPage(val parent: ReaderPage) : ReaderPage(parent.index, parent.url, parent.imageUrl) {

    override var chapter: ReaderChapter = parent.chapter

    init {
        status = State.Ready
        stream = parent.stream
        syncFromParent()
    }

    fun syncFromParent() {
        translation = parent.translation
        translatedStream = parent.translatedStream
        renderedTranslationReady = parent.renderedTranslationReady
        renderedVersion = parent.renderedVersion
        translationEditor = parent.translationEditor
        lazyTranslationLoader = parent.lazyTranslationLoader
    }
}
