package eu.kanade.tachiyomi.extension.novel.translation

class IncompleteNovelTranslationException : IllegalStateException(
    "A tradução do capítulo ficou incompleta. Tente novamente.",
)
