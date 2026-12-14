package eu.kanade.tachiyomi.ui.library

import androidx.compose.runtime.Immutable
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.model.MangaCover

@Immutable
data class LibraryItem(
    val libraryManga: LibraryManga,
    val downloadCount: Int,
    val unreadCount: Long,
    val isLocal: Boolean,
    val sourceName: String,
    val sourceLanguage: String,
    val badges: Badges,
) {
    val id: Long = libraryManga.id

    val coverData: MangaCover = MangaCover(
        mangaId = libraryManga.manga.id,
        sourceId = libraryManga.manga.source,
        isMangaFavorite = libraryManga.manga.favorite,
        url = libraryManga.manga.thumbnailUrl,
        lastModified = libraryManga.manga.coverLastModified,
    )

    @Immutable
    data class Badges(
        val downloadCount: Int,
        val unreadCount: Long,
        val isLocal: Boolean,
        val sourceLanguage: String,
    )
}
