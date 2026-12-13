package eu.kanade.tachiyomi.data.recommendations

import tachiyomi.domain.manga.model.Manga

enum class RecommendationMediaKind {
    MANGA,
    ANIME,
    NOVEL,
}

data class RecommendationItem(
    val id: String,
    val title: String,
    val coverUrl: String?,
    val url: String,
    val providerName: String,
    val providerCategory: String,
    val localManga: Manga? = null,
)

data class RecommendationProviderResult(
    val providerId: String,
    val providerName: String,
    val category: String,
    val items: List<RecommendationItem> = emptyList(),
    val errorMessage: String? = null,
)
