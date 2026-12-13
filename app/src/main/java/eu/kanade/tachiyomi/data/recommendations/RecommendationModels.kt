package eu.kanade.tachiyomi.data.recommendations

import androidx.compose.runtime.Immutable
import tachiyomi.domain.manga.model.Manga

enum class RecommendationMediaKind {
    MANGA,
    ANIME,
    NOVEL,
}

@Immutable
data class RecommendationItem(
    val id: String,
    val title: String,
    val coverUrl: String?,
    val url: String,
    val providerName: String,
    val providerCategory: String,
    val localManga: Manga? = null,
    val sourceId: Long? = null,
)

@Immutable
data class RecommendationProviderResult(
    val providerId: String,
    val providerName: String,
    val category: String,
    val items: List<RecommendationItem> = emptyList(),
    val errorMessage: String? = null,
)
