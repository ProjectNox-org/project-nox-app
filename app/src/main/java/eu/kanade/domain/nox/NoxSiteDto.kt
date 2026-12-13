package eu.kanade.domain.nox

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable

object ProjectNoxConstants {
    const val OFFICIAL_SITE_URL = "https://projectnox.org"
    const val OFFICIAL_DISCORD_URL = "https://discord.com/invite/qNAMYUEmGj"
    const val OFFICIAL_SOURCE_ID = 4_679_942_111_973_328_872L
    const val OFFICIAL_EXTENSION_PACKAGE = "eu.kanade.tachiyomi.extension.pt.projectnox"
    const val CLIENT_KIND_NOX_APP = "nox_app"
}

@Serializable
data class NoxVaultSession(
    val accessToken: String = "",
    val refreshToken: String = "",
    val expiresAtEpochMs: Long = 0L,
    val scopes: List<String> = emptyList(),
    val userId: String = "",
    val username: String = "",
    val displayName: String = "",
    val bio: String = "",
    val profileUrl: String = "",
    val avatarUrl: String = "",
    val avatarCropX: Float = 50f,
    val avatarCropY: Float = 50f,
    val avatarCropZoom: Float = 1f,
    val bannerUrl: String = "",
    val bannerCropX: Float = 50f,
    val bannerCropY: Float = 50f,
    val bannerCropZoom: Float = 1f,
    val bannerName: String = "",
    val frameId: String = "",
    val frameName: String = "",
    val frameColor: String = "",
    val nameColor: String = "",
    val equippedTitle: String = "",
    val badgeIcon: String = "",
    val badgeTitle: String = "",
    val level: Int = 1,
    val nextLevel: Int = 2,
    val xp: Long = 0L,
    val seasonXp: Long = 0L,
    val lifetimeXp: Long = 0L,
    val progressPercent: Int = 0,
    val xpNeededForNext: Long = 150L,
    val rankPosition: Int = 0,
    val seasonName: String = "",
    val seasonNumber: Int = 0,
    val unlockedAchievements: Int = 0,
    val totalAchievements: Int = 0,
    val ageStatus: String = "UNKNOWN",
    val adultAllowed: Boolean = false,
    val blurNsfw: Boolean = true,
    val xpEligible: Boolean = false,
    val xpReason: String = "",
    val hourlyLimit: Int = 20,
    val hourlyUsed: Int = 0,
    val dailyLimit: Int = 50,
    val dailyUsed: Int = 0,
    val cooldownSeconds: Int = 45,
    val lastSyncedEpochMs: Long = 0L,
)

@Serializable
data class NoxPendingSyncOp(
    val id: String,
    val chapterId: String,
    val page: Int,
    val completed: Boolean,
    val action: String = "progress",
    val clientUpdatedAtIso: String,
    val attempts: Int = 0,
)

@Serializable
data class NoxDeviceInitRequest(
    @SerialName("code_challenge") val codeChallenge: String,
    @SerialName("code_challenge_method") val codeChallengeMethod: String = "S256",
    @SerialName("device_name") val deviceName: String,
    @SerialName("client_kind") val clientKind: String = ProjectNoxConstants.CLIENT_KIND_NOX_APP,
    val scopes: List<String> = listOf(
        "catalog:read",
        "profile:read",
        "progress:sync",
        "library:sync",
        "adult:check",
        "xp:claim",
    ),
)

@Serializable
data class NoxDeviceInitResponse(
    @SerialName("device_code") val deviceCode: String = "",
    @SerialName("user_code") val userCode: String = "",
    @SerialName("verification_uri") val verificationUri: String = "",
    @SerialName("verification_uri_complete") val verificationUriComplete: String = "",
    @SerialName("expires_in") val expiresIn: Int = 600,
    val interval: Int = 3,
    val error: String = "",
)

@Serializable
data class NoxTokenExchangeRequest(
    @SerialName("grant_type") val grantType: String = "urn:ietf:params:oauth:grant-type:device_code",
    @SerialName("device_code") val deviceCode: String,
    @SerialName("code_verifier") val codeVerifier: String,
)

@Serializable
data class NoxRefreshRequest(
    @SerialName("refresh_token") val refreshToken: String,
)

@Serializable
data class NoxDirectLoginRequest(
    val identifier: String,
    val password: String,
    @SerialName("totp_code") val totpCode: String? = null,
    @SerialName("device_name") val deviceName: String,
    @SerialName("client_kind") val clientKind: String = ProjectNoxConstants.CLIENT_KIND_NOX_APP,
)

@Serializable
data class NoxRecoverRequest(
    val identifier: String,
)

@Serializable
data class NoxRecoverResponse(
    val ok: Boolean = false,
    val message: String = "",
    val error: String = "",
)

@Serializable
data class NoxTokenResponse(
    val ok: Boolean = false,
    @SerialName("access_token") val accessToken: String = "",
    @SerialName("refresh_token") val refreshToken: String = "",
    @SerialName("expires_in") val expiresIn: Long = 0L,
    @SerialName("expires_at") val expiresAt: String = "",
    val scopes: List<String> = emptyList(),
    @SerialName("requires_2fa") val requires2fa: Boolean = false,
    val error: String = "",
    val message: String = "",
)

@Serializable
data class NoxMeResponse(
    val ok: Boolean = false,
    val user: NoxUserDto? = null,
    val progression: NoxProgressionDto? = null,
    val ranking: NoxUserRankingDto? = null,
    val achievements: NoxUserAchievementsDto? = null,
    val stats: NoxUserStatsDto? = null,
    val preferences: NoxUserPrefsDto? = null,
    val capabilities: NoxMeCapabilitiesDto? = null,
    @SerialName("xp_limits") val xpLimits: NoxXpLimitsDto? = null,
    val error: String = "",
)

@Serializable
data class NoxImageCropDto(
    val x: Float = 50f,
    val y: Float = 50f,
    val zoom: Float = 1f,
)

@Serializable
data class NoxUserDto(
    val id: String = "",
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
    val bio: String? = null,
    @SerialName("profile_url") val profileUrl: String? = null,
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("avatar_crop") val avatarCrop: NoxImageCropDto? = null,
    @SerialName("banner_url") val bannerUrl: String? = null,
    @SerialName("banner_crop") val bannerCrop: NoxImageCropDto? = null,
    @SerialName("banner_name") val bannerName: String? = null,
    @SerialName("avatar_frame") val avatarFrame: NoxAvatarFrameDto? = null,
    @SerialName("name_color") val nameColor: String? = null,
    @SerialName("equipped_title") val equippedTitle: String? = null,
    val badge: NoxBadgeDto? = null,
)

@Serializable
data class NoxAvatarFrameDto(
    val id: String = "",
    val name: String? = null,
    val color: String? = null,
)

@Serializable
data class NoxBadgeDto(
    val id: String = "",
    val icon: String = "",
    val title: String = "",
)

@Serializable
data class NoxProgressionDto(
    val level: Int = 1,
    @SerialName("next_level") val nextLevel: Int = 2,
    val xp: Long = 0L,
    @SerialName("season_xp") val seasonXp: Long = 0L,
    @SerialName("lifetime_xp") val lifetimeXp: Long = 0L,
    @SerialName("progress_percent") val progressPercent: Int = 0,
    @SerialName("xp_needed_for_next") val xpNeededForNext: Long = 150L,
    @SerialName("current_title") val currentTitle: String = "",
)

@Serializable
data class NoxUserRankingDto(
    val position: Int? = null,
    val season: NoxSeasonDto? = null,
)

@Serializable
data class NoxSeasonDto(
    val id: String = "",
    val name: String = "",
    val number: Int = 1,
    @SerialName("ends_at") val endsAt: String? = null,
)

@Serializable
data class NoxUserAchievementsDto(
    @SerialName("unlocked_count") val unlockedCount: Int = 0,
    @SerialName("total_active") val totalActive: Int = 0,
    val recent: List<NoxSiteAchievementDto> = emptyList(),
)

@Serializable
data class NoxSiteAchievementDto(
    val id: String = "",
    val title: String = "",
    val description: String = "",
    val category: String = "",
    val rarity: String = "",
    @SerialName("xp_reward") val xpReward: Int = 0,
    val unlocked: Boolean = false,
    @SerialName("unlocked_at") val unlockedAt: String? = null,
)

@Serializable
data class NoxUserStatsDto(
    @SerialName("chapters_read") val chaptersRead: Int = 0,
    @SerialName("works_read") val worksRead: Int = 0,
    val favorites: Int = 0,
)

@Serializable
data class NoxUserPrefsDto(
    @SerialName("age_status") val ageStatus: String = "UNKNOWN",
    @SerialName("adult_allowed") val adultAllowed: Boolean = false,
    @SerialName("blur_nsfw") val blurNsfw: Boolean = true,
)

@Serializable
data class NoxMeCapabilitiesDto(
    @SerialName("xp_eligible") val xpEligible: Boolean = false,
    @SerialName("xp_reason") val xpReason: String = "",
    @SerialName("progress_sync") val progressSync: Boolean = true,
    @SerialName("library_sync") val librarySync: Boolean = true,
)

@Serializable
data class NoxXpLimitsDto(
    @SerialName("chapter_reward") val chapterReward: Int = 150,
    @SerialName("cooldown_seconds") val cooldownSeconds: Int = 90,
    @SerialName("cooldown_remaining_seconds") val cooldownRemainingSeconds: Int = 0,
    @SerialName("hourly_limit") val hourlyLimit: Int = 15,
    @SerialName("hourly_used") val hourlyUsed: Int = 0,
    @SerialName("daily_limit") val dailyLimit: Int = 40,
    @SerialName("daily_used") val dailyUsed: Int = 0,
)

@Serializable
data class NoxRankingResponseDto(
    val ok: Boolean = false,
    val season: NoxSeasonDto? = null,
    val page: Int = 1,
    @SerialName("total_members") val totalMembers: Int = 0,
    val members: List<NoxRankingMemberDto> = emptyList(),
    val me: NoxRankingMeDto? = null,
)

@Serializable
data class NoxRankingMemberDto(
    val rank: Int = 0,
    val id: String = "",
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("avatar_url") val avatarUrl: String? = null,
    @SerialName("season_xp") val seasonXp: Long = 0L,
    val level: Int = 1,
    val title: String = "",
    val badge: String = "",
    @SerialName("name_color") val nameColor: String? = null,
)

@Serializable
data class NoxRankingMeDto(
    val rank: Int = 0,
    val username: String = "",
    @SerialName("display_name") val displayName: String = "",
    @SerialName("season_xp") val seasonXp: Long = 0L,
    val level: Int = 1,
    val title: String = "",
    @SerialName("progress_percent") val progressPercent: Int = 0,
)

@Serializable
data class NoxProgressPullResponse(
    val ok: Boolean = false,
    val items: List<NoxProgressItemDto> = emptyList(),
    @SerialName("server_time") val serverTime: String = "",
)

@Serializable
data class NoxProgressItemDto(
    @SerialName("chapter_id") val chapterId: String = "",
    @SerialName("work_id") val workId: String = "",
    @SerialName("work_slug") val workSlug: String = "",
    @SerialName("work_title") val workTitle: String = "",
    @SerialName("chapter_number") val chapterNumber: Double = 0.0,
    @SerialName("chapter_display_number") val chapterDisplayNumber: String = "",
    @SerialName("total_pages") val totalPages: Int = 0,
    val page: Int = 1,
    @SerialName("max_page") val maxPage: Int = 1,
    @SerialName("completed_at") val completedAt: String? = null,
    @SerialName("updated_at") val updatedAt: String = "",
)

@Serializable
data class NoxProgressEventBody(
    @SerialName("chapter_id") val chapterId: String,
    val page: Int,
    val completed: Boolean = false,
    val action: String = "progress",
    @SerialName("client_updated_at") val clientUpdatedAt: String? = null,
    @SerialName("client_event_id") val clientEventId: String,
)

@Serializable
data class NoxProgressBatchBody(
    val events: List<NoxProgressEventBody>,
)

@Serializable
data class NoxHistoryResponse(
    val ok: Boolean = false,
    val items: List<NoxHistoryItemDto> = emptyList(),
    @SerialName("has_more") val hasMore: Boolean = false,
)

@Serializable
data class NoxHistoryItemDto(
    @SerialName("work_id") val workId: String = "",
    @SerialName("work_slug") val workSlug: String = "",
    @SerialName("work_title") val workTitle: String = "",
    @SerialName("cover_url") val coverUrl: String? = null,
    @SerialName("is_adult") val isAdult: Boolean = false,
    @SerialName("chapter_id") val chapterId: String = "",
    @SerialName("chapter_number") val chapterNumber: Double = 0.0,
    @SerialName("chapter_display_number") val chapterDisplayNumber: String = "",
    @SerialName("chapter_title") val chapterTitle: String? = null,
    val page: Int = 1,
    @SerialName("total_pages") val totalPages: Int = 1,
    val completed: Boolean = false,
    @SerialName("updated_at") val updatedAt: String = "",
)

@Serializable
data class NoxAchievementsResponse(
    val ok: Boolean = false,
    @SerialName("unlocked_count") val unlockedCount: Int = 0,
    @SerialName("total_active") val totalActive: Int = 0,
    val items: List<NoxSiteAchievementDto> = emptyList(),
)

@Serializable
data class NoxSessionsResponse(
    val ok: Boolean = false,
    val sessions: List<NoxConnectedDeviceDto> = emptyList(),
)

@Serializable
data class NoxConnectedDeviceDto(
    val id: String = "",
    @SerialName("device_name") val deviceName: String = "",
    @SerialName("client_kind") val clientKind: String = "",
    val scopes: List<String> = emptyList(),
    @SerialName("created_at") val createdAt: String = "",
    @SerialName("last_used_at") val lastUsedAt: String? = null,
    @SerialName("expires_at") val expiresAt: String? = null,
    @SerialName("is_current") val isCurrent: Boolean = false,
)

@Serializable
data class NoxReadingStartBody(
    @SerialName("chapter_id") val chapterId: String,
    val page: Int = 1,
)

@Serializable
data class NoxReadingStartResponse(
    val ok: Boolean = false,
    @SerialName("session_token") val sessionToken: String = "",
    @SerialName("chapter_id") val chapterId: String = "",
    @SerialName("work_kind") val workKind: String = "MANGA",
    @SerialName("total_pages") val totalPages: Int = 1,
    @SerialName("min_dwell_seconds") val minDwellSeconds: Int = 15,
    @SerialName("min_heartbeats") val minHeartbeats: Int = 1,
    val error: String = "",
)

@Serializable
data class NoxReadingHeartbeatBody(
    @SerialName("chapter_id") val chapterId: String,
    @SerialName("session_token") val sessionToken: String,
    val page: Int,
)

@Serializable
data class NoxReadingCompleteBody(
    @SerialName("chapter_id") val chapterId: String,
    @SerialName("session_token") val sessionToken: String,
    val page: Int,
)

@Serializable
data class NoxUnlockedAchievementEventDto(
    val id: String = "",
    val title: String = "",
    val rarity: String? = null,
    @SerialName("xp_reward") val xpReward: Int = 0,
)

@Serializable
data class NoxReadingCompleteResponse(
    val ok: Boolean = false,
    val awarded: Boolean = false,
    @SerialName("xp_gained") val xpGained: Int = 0,
    val reason: String = "",
    @SerialName("current_xp") val currentXp: Long = 0L,
    @SerialName("season_xp") val seasonXp: Long = 0L,
    @SerialName("lifetime_xp") val lifetimeXp: Long = 0L,
    @SerialName("previous_level") val previousLevel: Int = 1,
    val level: Int = 1,
    @SerialName("leveled_up") val leveledUp: Boolean = false,
    @SerialName("progress_percent") val progressPercent: Int = 0,
    @SerialName("xp_needed_for_next") val xpNeededForNext: Long = 0L,
    @SerialName("rank_position") val rankPosition: Int? = null,
    @SerialName("newly_unlocked_achievements") val newlyUnlockedAchievements: List<NoxUnlockedAchievementEventDto> =
        emptyList(),
)

@Serializable
data class NoxHistoryClearBody(
    @SerialName("work_id") val workId: String? = null,
    @SerialName("clear_all") val clearAll: Boolean = false,
)

@Serializable
data class NoxLibrarySyncBody(
    @SerialName("work_id") val workId: String,
    val favorite: Boolean? = null,
    val following: Boolean? = null,
    val status: String? = null,
    val remove: Boolean? = null,
)

@Serializable
data class NoxWorkIdResponseDto(
    val ok: Boolean = false,
    val id: String = "",
)

@Serializable
data class NoxProgressResultItemDto(
    val ok: Boolean = true,
    val status: Int = 200,
    @SerialName("chapter_id") val chapterId: String = "",
)

@Serializable
data class NoxProgressBatchResponseDto(
    val ok: Boolean = true,
    val results: List<NoxProgressResultItemDto> = emptyList(),
)
