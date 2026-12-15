package eu.kanade.tachiyomi.data.track.anilist.dto

import kotlinx.serialization.Serializable

@Serializable
data class ALSearchItem(
    val id: Long,
    val title: ALItemTitle,
    val coverImage: ItemCover,
    val description: String?,
    val format: String? = null,
    val status: String?,
    val startDate: ALFuzzyDate,
    val chapters: Long? = null,
    val episodes: Long? = null,
    val averageScore: Int?,
    val staff: ALStaff,
    val countryOfOrigin: String = "",
    val synonyms: List<String> = emptyList(),
) {
    fun toALManga(): ALManga = ALManga(
        remoteId = id,
        title = title.userPreferred,
        imageUrl = coverImage.large,
        description = description,
        format = when (val resolvedFormat = format) {
            null -> "Manga"
            "MANGA" -> when (countryOfOrigin) {
                "KR" -> "Manhwa"
                "CN", "TW" -> "Manhua"
                else -> "Manga"
            }
            else -> resolvedFormat.replace("_", "-")
        },
        publishingStatus = status ?: "",
        startDateFuzzy = startDate.toEpochMilli(),
        totalChapters = (episodes ?: chapters) ?: 0,
        averageScore = averageScore ?: -1,
        staff = staff,
        alternativeTitles = listOfNotNull(
            title.english,
            title.romaji,
            title.native,
            title.userPreferred,
        ).plus(synonyms)
            .map { it.trim() }
            .filter { it.isNotBlank() }
            .distinct(),
    )
}

@Serializable
data class ALItemTitle(
    val userPreferred: String,
    val romaji: String? = null,
    val english: String? = null,
    val native: String? = null,
)

@Serializable
data class ItemCover(
    val large: String,
)

@Serializable
data class ALStaff(
    val edges: List<ALEdge>,
)

@Serializable
data class ALEdge(
    val role: String,
    val id: Int,
    val node: ALStaffNode,
)

@Serializable
data class ALStaffNode(
    val name: ALStaffName,
)

@Serializable
data class ALStaffName(
    val userPreferred: String?,
    val native: String?,
    val full: String?,
) {
    operator fun invoke(): String? {
        return userPreferred ?: full ?: native
    }
}
