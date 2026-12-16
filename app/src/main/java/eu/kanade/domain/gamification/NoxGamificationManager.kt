// Full gamification, streak, rarity & 116-achievement system adapted from Tadami
// (https://github.com/andarcanum/Tadami-Aniyomi-fork), Apache-2.0.
package eu.kanade.domain.gamification

import android.app.Application
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import dev.icerock.moko.resources.StringResource
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.source.INovelSource
import tachiyomi.i18n.rarity_uncommon
import tachiyomi.i18n.rarity_rare
import tachiyomi.i18n.rarity_mythic
import tachiyomi.i18n.rarity_legendary
import tachiyomi.i18n.rarity_epic
import tachiyomi.i18n.rarity_common
import tachiyomi.i18n.gamification_level_veteran
import tachiyomi.i18n.gamification_level_novice
import tachiyomi.i18n.gamification_level_mythic
import tachiyomi.i18n.gamification_level_master
import tachiyomi.i18n.gamification_level_legend
import tachiyomi.i18n.gamification_level_expert
import tachiyomi.i18n.gamification_level_experienced
import tachiyomi.i18n.ach_yearly_devotee_t_title
import tachiyomi.i18n.ach_yearly_devotee_t_desc
import tachiyomi.i18n.ach_week_warrior_t_title
import tachiyomi.i18n.ach_week_warrior_t_desc
import tachiyomi.i18n.ach_watch_50_episodes_t_title
import tachiyomi.i18n.ach_watch_50_episodes_t_desc
import tachiyomi.i18n.ach_watch_500_episodes_t_title
import tachiyomi.i18n.ach_watch_500_episodes_t_desc
import tachiyomi.i18n.ach_watch_10_episodes_t_title
import tachiyomi.i18n.ach_watch_10_episodes_t_desc
import tachiyomi.i18n.ach_watch_100_episodes_t_title
import tachiyomi.i18n.ach_watch_100_episodes_t_desc
import tachiyomi.i18n.ach_watch_1000_episodes_t_title
import tachiyomi.i18n.ach_watch_1000_episodes_t_desc
import tachiyomi.i18n.ach_void_broadcast_unlocked_t_title
import tachiyomi.i18n.ach_void_broadcast_unlocked_t_desc
import tachiyomi.i18n.ach_trophy_hunter_t_title
import tachiyomi.i18n.ach_trophy_hunter_t_desc
import tachiyomi.i18n.ach_trinity_master_t_title
import tachiyomi.i18n.ach_trinity_master_t_desc
import tachiyomi.i18n.ach_trinity_legend_t_title
import tachiyomi.i18n.ach_trinity_legend_t_desc
import tachiyomi.i18n.ach_trinity_initiate_t_title
import tachiyomi.i18n.ach_trinity_initiate_t_desc
import tachiyomi.i18n.ach_time_paradox_t_title
import tachiyomi.i18n.ach_time_paradox_t_desc
import tachiyomi.i18n.ach_three_realms_collector_t_title
import tachiyomi.i18n.ach_three_realms_collector_t_desc
import tachiyomi.i18n.ach_theme_changer_t_title
import tachiyomi.i18n.ach_theme_changer_t_desc
import tachiyomi.i18n.ach_the_finisher_t_title
import tachiyomi.i18n.ach_the_finisher_t_desc
import tachiyomi.i18n.ach_the_closer_t_title
import tachiyomi.i18n.ach_the_closer_t_desc
import tachiyomi.i18n.ach_stats_viewer_t_title
import tachiyomi.i18n.ach_stats_viewer_t_desc
import tachiyomi.i18n.ach_slice_of_life_zen_t_title
import tachiyomi.i18n.ach_slice_of_life_zen_t_desc
import tachiyomi.i18n.ach_settings_explorer_t_title
import tachiyomi.i18n.ach_settings_explorer_t_desc
import tachiyomi.i18n.ach_secret_weeb_awakening_t_title
import tachiyomi.i18n.ach_secret_weeb_awakening_t_desc
import tachiyomi.i18n.ach_secret_shonen_t_title
import tachiyomi.i18n.ach_secret_shonen_t_desc
import tachiyomi.i18n.ach_secret_shadow_monarch_t_title
import tachiyomi.i18n.ach_secret_shadow_monarch_t_desc
import tachiyomi.i18n.ach_secret_saitama_t_title
import tachiyomi.i18n.ach_secret_saitama_t_desc
import tachiyomi.i18n.ach_secret_onepiece_t_title
import tachiyomi.i18n.ach_secret_onepiece_t_desc
import tachiyomi.i18n.ach_secret_lelouch_t_title
import tachiyomi.i18n.ach_secret_lelouch_t_desc
import tachiyomi.i18n.ach_secret_jojo_t_title
import tachiyomi.i18n.ach_secret_jojo_t_desc
import tachiyomi.i18n.ach_secret_isekai_truck_t_title
import tachiyomi.i18n.ach_secret_isekai_truck_t_desc
import tachiyomi.i18n.ach_secret_harem_king_t_title
import tachiyomi.i18n.ach_secret_harem_king_t_desc
import tachiyomi.i18n.ach_secret_hall_unlocked_t_title
import tachiyomi.i18n.ach_secret_hall_unlocked_t_desc
import tachiyomi.i18n.ach_secret_goku_t_title
import tachiyomi.i18n.ach_secret_goku_t_desc
import tachiyomi.i18n.ach_secret_eren_t_title
import tachiyomi.i18n.ach_secret_eren_t_desc
import tachiyomi.i18n.ach_secret_deku_t_title
import tachiyomi.i18n.ach_secret_deku_t_desc
import tachiyomi.i18n.ach_secret_crybaby_t_title
import tachiyomi.i18n.ach_secret_crybaby_t_desc
import tachiyomi.i18n.ach_secret_chad_t_title
import tachiyomi.i18n.ach_secret_chad_t_desc
import tachiyomi.i18n.ach_season_champion_t_title
import tachiyomi.i18n.ach_season_champion_t_desc
import tachiyomi.i18n.ach_search_user_t_title
import tachiyomi.i18n.ach_search_user_t_desc
import tachiyomi.i18n.ach_save_5_quotes_t_title
import tachiyomi.i18n.ach_save_5_quotes_t_desc
import tachiyomi.i18n.ach_romance_devotee_t_title
import tachiyomi.i18n.ach_romance_devotee_t_desc
import tachiyomi.i18n.ach_reading_immersion_silver_t_title
import tachiyomi.i18n.ach_reading_immersion_silver_t_desc
import tachiyomi.i18n.ach_reading_immersion_platinum_t_title
import tachiyomi.i18n.ach_reading_immersion_platinum_t_desc
import tachiyomi.i18n.ach_reading_immersion_gold_t_title
import tachiyomi.i18n.ach_reading_immersion_gold_t_desc
import tachiyomi.i18n.ach_reading_immersion_bronze_t_title
import tachiyomi.i18n.ach_reading_immersion_bronze_t_desc
import tachiyomi.i18n.ach_read_long_novel_t_title
import tachiyomi.i18n.ach_read_long_novel_t_desc
import tachiyomi.i18n.ach_read_long_manga_t_title
import tachiyomi.i18n.ach_read_long_manga_t_desc
import tachiyomi.i18n.ach_read_50_novel_chapters_t_title
import tachiyomi.i18n.ach_read_50_novel_chapters_t_desc
import tachiyomi.i18n.ach_read_50_chapters_t_title
import tachiyomi.i18n.ach_read_50_chapters_t_desc
import tachiyomi.i18n.ach_read_500_novel_chapters_t_title
import tachiyomi.i18n.ach_read_500_novel_chapters_t_desc
import tachiyomi.i18n.ach_read_500_chapters_t_title
import tachiyomi.i18n.ach_read_500_chapters_t_desc
import tachiyomi.i18n.ach_read_10_novel_chapters_t_title
import tachiyomi.i18n.ach_read_10_novel_chapters_t_desc
import tachiyomi.i18n.ach_read_10_chapters_t_title
import tachiyomi.i18n.ach_read_10_chapters_t_desc
import tachiyomi.i18n.ach_read_100_novel_chapters_t_title
import tachiyomi.i18n.ach_read_100_novel_chapters_t_desc
import tachiyomi.i18n.ach_read_100_chapters_t_title
import tachiyomi.i18n.ach_read_100_chapters_t_desc
import tachiyomi.i18n.ach_read_1000_novel_chapters_t_title
import tachiyomi.i18n.ach_read_1000_novel_chapters_t_desc
import tachiyomi.i18n.ach_read_1000_chapters_t_title
import tachiyomi.i18n.ach_read_1000_chapters_t_desc
import tachiyomi.i18n.ach_rank_up_9_t_title
import tachiyomi.i18n.ach_rank_up_9_t_desc
import tachiyomi.i18n.ach_rank_up_8_t_title
import tachiyomi.i18n.ach_rank_up_8_t_desc
import tachiyomi.i18n.ach_rank_up_7_t_title
import tachiyomi.i18n.ach_rank_up_7_t_desc
import tachiyomi.i18n.ach_rank_up_6_t_title
import tachiyomi.i18n.ach_rank_up_6_t_desc
import tachiyomi.i18n.ach_rank_up_5_t_title
import tachiyomi.i18n.ach_rank_up_5_t_desc
import tachiyomi.i18n.ach_rank_up_4_t_title
import tachiyomi.i18n.ach_rank_up_4_t_desc
import tachiyomi.i18n.ach_rank_up_3_t_title
import tachiyomi.i18n.ach_rank_up_3_t_desc
import tachiyomi.i18n.ach_rank_up_2_t_title
import tachiyomi.i18n.ach_rank_up_2_t_desc
import tachiyomi.i18n.ach_rank_up_1_t_title
import tachiyomi.i18n.ach_rank_up_1_t_desc
import tachiyomi.i18n.ach_rank_up_10_t_title
import tachiyomi.i18n.ach_rank_up_10_t_desc
import tachiyomi.i18n.ach_persistent_clicker_t_title
import tachiyomi.i18n.ach_persistent_clicker_t_desc
import tachiyomi.i18n.ach_perfect_balance_t_title
import tachiyomi.i18n.ach_perfect_balance_t_desc
import tachiyomi.i18n.ach_night_owl_t_title
import tachiyomi.i18n.ach_night_owl_t_desc
import tachiyomi.i18n.ach_month_master_t_title
import tachiyomi.i18n.ach_month_master_t_desc
import tachiyomi.i18n.ach_master_achiever_t_title
import tachiyomi.i18n.ach_master_achiever_t_desc
import tachiyomi.i18n.ach_marathon_reader_t_title
import tachiyomi.i18n.ach_marathon_reader_t_desc
import tachiyomi.i18n.ach_library_titan_t_title
import tachiyomi.i18n.ach_library_titan_t_desc
import tachiyomi.i18n.ach_library_hoarder_t_title
import tachiyomi.i18n.ach_library_hoarder_t_desc
import tachiyomi.i18n.ach_library_god_t_title
import tachiyomi.i18n.ach_library_god_t_desc
import tachiyomi.i18n.ach_library_collector_t_title
import tachiyomi.i18n.ach_library_collector_t_desc
import tachiyomi.i18n.ach_lattice_resonance_t_title
import tachiyomi.i18n.ach_lattice_resonance_t_desc
import tachiyomi.i18n.ach_isekai_addict_t_title
import tachiyomi.i18n.ach_isekai_addict_t_desc
import tachiyomi.i18n.ach_hybrid_connoisseur_t_title
import tachiyomi.i18n.ach_hybrid_connoisseur_t_desc
import tachiyomi.i18n.ach_horror_aficionado_t_title
import tachiyomi.i18n.ach_horror_aficionado_t_desc
import tachiyomi.i18n.ach_genre_explorer_ultimate_t_title
import tachiyomi.i18n.ach_genre_explorer_ultimate_t_desc
import tachiyomi.i18n.ach_genre_explorer_t_title
import tachiyomi.i18n.ach_genre_explorer_t_desc
import tachiyomi.i18n.ach_genre_explorer_complete_t_title
import tachiyomi.i18n.ach_genre_explorer_complete_t_desc
import tachiyomi.i18n.ach_first_novel_chapter_t_title
import tachiyomi.i18n.ach_first_novel_chapter_t_desc
import tachiyomi.i18n.ach_first_episode_t_title
import tachiyomi.i18n.ach_first_episode_t_desc
import tachiyomi.i18n.ach_first_chapter_t_title
import tachiyomi.i18n.ach_first_chapter_t_desc
import tachiyomi.i18n.ach_filter_master_t_title
import tachiyomi.i18n.ach_filter_master_t_desc
import tachiyomi.i18n.ach_event_horizon_cartographer_t_title
import tachiyomi.i18n.ach_event_horizon_cartographer_t_desc
import tachiyomi.i18n.ach_early_bird_t_title
import tachiyomi.i18n.ach_early_bird_t_desc
import tachiyomi.i18n.ach_download_starter_t_title
import tachiyomi.i18n.ach_download_starter_t_desc
import tachiyomi.i18n.ach_crystal_memorial_v1_t_title
import tachiyomi.i18n.ach_crystal_memorial_v1_t_desc
import tachiyomi.i18n.ach_cross_media_champion_silver_t_title
import tachiyomi.i18n.ach_cross_media_champion_silver_t_desc
import tachiyomi.i18n.ach_cross_media_champion_gold_t_title
import tachiyomi.i18n.ach_cross_media_champion_gold_t_desc
import tachiyomi.i18n.ach_cross_media_champion_bronze_t_title
import tachiyomi.i18n.ach_cross_media_champion_bronze_t_desc
import tachiyomi.i18n.ach_content_overlord_t_title
import tachiyomi.i18n.ach_content_overlord_t_desc
import tachiyomi.i18n.ach_content_master_t_title
import tachiyomi.i18n.ach_content_master_t_desc
import tachiyomi.i18n.ach_content_god_t_title
import tachiyomi.i18n.ach_content_god_t_desc
import tachiyomi.i18n.ach_complete_50_novel_t_title
import tachiyomi.i18n.ach_complete_50_novel_t_desc
import tachiyomi.i18n.ach_complete_50_manga_t_title
import tachiyomi.i18n.ach_complete_50_manga_t_desc
import tachiyomi.i18n.ach_complete_50_anime_t_title
import tachiyomi.i18n.ach_complete_50_anime_t_desc
import tachiyomi.i18n.ach_complete_1_novel_t_title
import tachiyomi.i18n.ach_complete_1_novel_t_desc
import tachiyomi.i18n.ach_complete_1_manga_t_title
import tachiyomi.i18n.ach_complete_1_manga_t_desc
import tachiyomi.i18n.ach_complete_1_anime_t_title
import tachiyomi.i18n.ach_complete_1_anime_t_desc
import tachiyomi.i18n.ach_complete_10_novel_t_title
import tachiyomi.i18n.ach_complete_10_novel_t_desc
import tachiyomi.i18n.ach_complete_10_manga_t_title
import tachiyomi.i18n.ach_complete_10_manga_t_desc
import tachiyomi.i18n.ach_complete_10_anime_t_title
import tachiyomi.i18n.ach_complete_10_anime_t_desc
import tachiyomi.i18n.ach_chapter_collector_t_title
import tachiyomi.i18n.ach_chapter_collector_t_desc
import tachiyomi.i18n.ach_cat_secret
import tachiyomi.i18n.ach_cat_novel
import tachiyomi.i18n.ach_cat_manga
import tachiyomi.i18n.ach_cat_general
import tachiyomi.i18n.ach_cat_anime
import tachiyomi.i18n.ach_balanced_fan_t_title
import tachiyomi.i18n.ach_balanced_fan_t_desc
import tachiyomi.i18n.ach_backup_master_t_title
import tachiyomi.i18n.ach_backup_master_t_desc
import tachiyomi.i18n.ach_aurora_heart_t_title
import tachiyomi.i18n.ach_aurora_heart_t_desc
import tachiyomi.i18n.ach_anime_novel_hybrid_silver_t_title
import tachiyomi.i18n.ach_anime_novel_hybrid_silver_t_desc
import tachiyomi.i18n.ach_anime_novel_hybrid_gold_t_title
import tachiyomi.i18n.ach_anime_novel_hybrid_gold_t_desc
import tachiyomi.i18n.ach_anime_novel_hybrid_bronze_t_title
import tachiyomi.i18n.ach_anime_novel_hybrid_bronze_t_desc
import tachiyomi.i18n.ach_advanced_explorer_t_title
import tachiyomi.i18n.ach_advanced_explorer_t_desc
import tachiyomi.i18n.ach_achievement_hunter_t_title
import tachiyomi.i18n.ach_achievement_hunter_t_desc
import tachiyomi.i18n.ach_achievement_completionist_t_title
import tachiyomi.i18n.ach_achievement_completionist_t_desc
import tachiyomi.i18n.ach_achievement_collector_t_title
import tachiyomi.i18n.ach_achievement_collector_t_desc
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.history.interactor.GetTotalReadDuration
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.interactor.GetManga
import tachiyomi.domain.manga.repository.MangaRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.i18n.MR
import java.io.File
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.util.Calendar
import java.util.Locale
import kotlin.math.pow

enum class AchievementCategory(val titleRes: StringResource) {
    MANGA(MR.strings.ach_cat_manga),
    ANIME(MR.strings.ach_cat_anime),
    NOVEL(MR.strings.ach_cat_novel),
    GENERAL(MR.strings.ach_cat_general),
    SECRET(MR.strings.ach_cat_secret),
}

enum class AchievementRarity(
    val titleRes: StringResource,
    val colorArgb: Long,
) {
    COMMON(MR.strings.rarity_common, 0xFF94A3B8L),
    UNCOMMON(MR.strings.rarity_uncommon, 0xFF22C55EL),
    RARE(MR.strings.rarity_rare, 0xFF3B82F6L),
    EPIC(MR.strings.rarity_epic, 0xFFA855F7L),
    LEGENDARY(MR.strings.rarity_legendary, 0xFFF59E0BL),
    MYTHIC(MR.strings.rarity_mythic, 0xFFEF4444L),
    ;

    val isCelebrated: Boolean get() = ordinal >= RARE.ordinal
}

data class AchievementDef(
    val id: String,
    val category: AchievementCategory,
    val rarity: AchievementRarity,
    val titleRes: StringResource,
    val descRes: StringResource,
    val threshold: Int,
    val xpReward: Int,
    val badgeIcon: String,
    val isSecret: Boolean = false,
    val isHidden: Boolean = false,
)

sealed interface UnlockBannerEvent {
    data class Single(val achievement: AchievementDef) : UnlockBannerEvent
    data class Group(val achievements: List<AchievementDef>, val totalXp: Int) : UnlockBannerEvent
}

@Serializable
data class GamificationState(
    val totalXp: Int = 0,
    val chaptersRead: Int = 0,
    val episodesWatched: Int = 0,
    val novelChaptersRead: Int = 0,
    val mangaCompleted: Int = 0,
    val animeCompleted: Int = 0,
    val novelCompleted: Int = 0,
    val libraryCount: Int = 0,
    val mangaLibraryCount: Int = 0,
    val animeLibraryCount: Int = 0,
    val novelLibraryCount: Int = 0,
    val distinctGenresCount: Int = 0,
    val distinctSourcesCount: Int = 0,
    val romanceCount: Int = 0,
    val horrorCount: Int = 0,
    val isekaiCount: Int = 0,
    val sliceOfLifeCount: Int = 0,
    val haremCount: Int = 0,
    val shonenCount: Int = 0,
    val darkFantasyUnlocked: Boolean = false,
    val completedCrybaby: Boolean = false,
    val completedDeku: Boolean = false,
    val completedEren: Boolean = false,
    val completedLelouch: Boolean = false,
    val hasJojoInLibrary: Boolean = false,
    val longMangaReached: Boolean = false,
    val longNovelReached: Boolean = false,
    val downloadsCount: Int = 0,
    val searchCount: Int = 0,
    val advancedSearchCount: Int = 0,
    val filterCount: Int = 0,
    val backupCount: Int = 0,
    val settingsVisits: Int = 0,
    val statsVisits: Int = 0,
    val themeChanges: Int = 0,
    val persistentClicks: Int = 0,
    val quotesSaved: Int = 0,
    val maxSessionMinutes: Int = 0,
    val secretHallVisited: Boolean = false,
    val timeParadoxTriggered: Boolean = false,
    val voidBroadcastTriggered: Boolean = false,
    val auroraHeartTriggered: Boolean = false,
    val latticeResonanceTriggered: Boolean = false,
    val crystalMemorialTriggered: Boolean = false,
    val nightOwlTriggered: Boolean = false,
    val earlyBirdTriggered: Boolean = false,
    val activeDates: List<String> = emptyList(),
    val longestStreak: Int = 0,
    val unlockedAt: Map<String, Long> = emptyMap(),
    val awardedKeys: List<String> = emptyList(),
    val schemaVersion: Int = 2,
) {
    val level: Int get() = NoxGamificationManager.levelFromTotalXp(totalXp)
    val levelNameRes: StringResource get() = NoxGamificationManager.levelNameRes(level)
    val currentLevelXp: Int get() = NoxGamificationManager.currentLevelProgressXp(totalXp, level)
    val xpToNextLevel: Int get() = NoxGamificationManager.xpForLevel(level + 1)
    val currentStreak: Int get() = NoxGamificationManager.computeCurrentStreak(activeDates)
    val totalCompleted: Int get() = mangaCompleted + animeCompleted + novelCompleted
}

@Serializable
data class ShowcaseProfile(
    val displayName: String = "",
    val bio: String = "",
    val avatarPath: String = "",
    val bannerPath: String = "",
    val featuredAchievements: List<String> = emptyList(),
    val showName: Boolean = true,
    val showBio: Boolean = true,
    val showAvatar: Boolean = true,
    val showStats: Boolean = true,
    val showLevelXp: Boolean = true,
    val showAchievements: Boolean = true,
)

class NoxGamificationManager(
    private val app: Application,
    private val preferenceStore: PreferenceStore,
    private val basePreferences: BasePreferences,
    private val sourceManager: SourceManager,
    private val getManga: GetManga,
    private val getLibraryManga: GetLibraryManga,
    private val mangaRepository: MangaRepository? = null,
    private val getChaptersByMangaId: GetChaptersByMangaId? = null,
    private val getTotalReadDuration: GetTotalReadDuration? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }

    val enabledPref = preferenceStore.getBoolean("nox_gamification_enabled", true)
    private val statePref = preferenceStore.getString("nox_gamification_state_v1", "")
    private val profilePref = preferenceStore.getString("nox_showcase_profile_v1", "")

    private val _state = MutableStateFlow(loadState())
    val state: StateFlow<GamificationState> = _state.asStateFlow()

    private val _profile = MutableStateFlow(loadProfile())
    val profile: StateFlow<ShowcaseProfile> = _profile.asStateFlow()

    private val _unlockQueue = MutableStateFlow<List<UnlockBannerEvent>>(emptyList())
    val unlockQueue: StateFlow<List<UnlockBannerEvent>> = _unlockQueue.asStateFlow()

    private fun loadState(): GamificationState {
        val raw = statePref.get()
        if (raw.isBlank()) return GamificationState()
        val parsed = runCatching { json.decodeFromString<GamificationState>(raw) }.getOrDefault(GamificationState())
        return migrateLegacyState(parsed)
    }

    private fun migrateLegacyState(parsed: GamificationState): GamificationState {
        if (parsed.schemaVersion >= 2) return parsed
        val migratedUnlocked = mutableMapOf<String, Long>()
        for ((k, ts) in parsed.unlockedAt) {
            val mappedKey = LEGACY_ID_MIGRATION[k] ?: k
            val existingTs = migratedUnlocked[mappedKey]
            migratedUnlocked[mappedKey] = if (existingTs != null) minOf(existingTs, ts) else ts
        }
        val cleanedAwarded = if (parsed.awardedKeys.size > MAX_AWARDED_KEYS) {
            parsed.awardedKeys.takeLast(MAX_AWARDED_KEYS)
        } else {
            parsed.awardedKeys
        }
        return parsed.copy(
            unlockedAt = migratedUnlocked,
            awardedKeys = cleanedAwarded,
            schemaVersion = 2,
        )
    }

    private fun loadProfile(): ShowcaseProfile {
        val raw = profilePref.get()
        if (raw.isBlank()) return ShowcaseProfile()
        return runCatching { json.decodeFromString<ShowcaseProfile>(raw) }.getOrDefault(ShowcaseProfile())
    }

    private fun persistState(newState: GamificationState) {
        _state.value = newState
        statePref.set(json.encodeToString(newState))
    }

    private fun persistProfile(newProfile: ShowcaseProfile) {
        _profile.value = newProfile
        profilePref.set(json.encodeToString(newProfile))
    }

    private fun enqueueUnlocked(newlyUnlocked: List<AchievementDef>) {
        if (newlyUnlocked.isEmpty()) return
        val event = if (newlyUnlocked.size >= 2) {
            UnlockBannerEvent.Group(newlyUnlocked, newlyUnlocked.sumOf { it.xpReward })
        } else {
            UnlockBannerEvent.Single(newlyUnlocked.first())
        }
        _unlockQueue.value = _unlockQueue.value + event
    }

    fun consumeUnlockBanner() {
        val current = _unlockQueue.value
        if (current.isNotEmpty()) {
            _unlockQueue.value = current.drop(1)
        }
    }

    fun onChaptersMarkedRead(chapters: List<Chapter>) {
        if (!enabledPref.get() || basePreferences.incognitoMode.get()) return
        if (chapters.isEmpty()) return
        scope.launch {
            var shouldSync = false
            mutex.withLock {
                var cur = _state.value
                val awarded = cur.awardedKeys.toMutableList()
                val awardedSet = awarded.toHashSet()
                var gainedXp = 0
                var dManga = 0
                var dAnime = 0
                var dNovel = 0
                val sourceCache = hashMapOf<Long, Int>()

                for (ch in chapters) {
                    if (!ch.read) continue
                    val awardKey = "ch:${ch.id}"
                    if (!awardedSet.add(awardKey)) continue
                    awarded.add(awardKey)

                    val medium = sourceCache.getOrPut(ch.mangaId) {
                        val manga = getManga.await(ch.mangaId)
                        val src = manga?.source?.let(sourceManager::get)
                        classifySourceMedium(src, manga?.title.orEmpty(), manga?.url.orEmpty())
                    }
                    when (medium) {
                        MEDIUM_ANIME -> dAnime++
                        MEDIUM_NOVEL -> dNovel++
                        else -> dManga++
                    }
                    gainedXp += XP_PER_CHAPTER
                }

                if (gainedXp == 0) return@withLock

                val cal = Calendar.getInstance()
                val hour = cal.get(Calendar.HOUR_OF_DAY)
                val todayStr = LocalDate.now().format(DateTimeFormatter.ISO_LOCAL_DATE)
                val yesterdayStr = LocalDate.now().minusDays(1).format(DateTimeFormatter.ISO_LOCAL_DATE)

                val nightOwl = cur.nightOwlTriggered || (hour in 2..4)
                val earlyBird = cur.earlyBirdTriggered || (hour in 6..8)
                val timeParadox = cur.timeParadoxTriggered || (hour == 0 && cal.get(Calendar.MINUTE) <= 5)

                val newDates = if (todayStr in cur.activeDates) {
                    cur.activeDates
                } else {
                    (cur.activeDates + todayStr).takeLast(MAX_STREAK_DATES)
                }
                val updatedStreak = computeCurrentStreak(newDates, today = LocalDate.now())
                val newLongest = maxOf(cur.longestStreak, updatedStreak)

                val trimmedAwarded = if (awarded.size > MAX_AWARDED_KEYS) {
                    awarded.takeLast(MAX_AWARDED_KEYS)
                } else {
                    awarded
                }

                cur = cur.copy(
                    totalXp = cur.totalXp + gainedXp,
                    chaptersRead = cur.chaptersRead + dManga,
                    episodesWatched = cur.episodesWatched + dAnime,
                    novelChaptersRead = cur.novelChaptersRead + dNovel,
                    nightOwlTriggered = nightOwl,
                    earlyBirdTriggered = earlyBird,
                    timeParadoxTriggered = timeParadox || (yesterdayStr in cur.activeDates && hour == 0),
                    activeDates = newDates,
                    longestStreak = newLongest,
                    awardedKeys = trimmedAwarded,
                )
                val (evaluated, unlockedDefs) = evaluateUnlocksWithEvents(cur)
                persistState(evaluated)
                enqueueUnlocked(unlockedDefs)
                shouldSync = true
            }
            if (shouldSync) {
                syncLibraryStats()
            }
        }
    }

    /**
     * Recomputes library & database totals accurately, covering all pre-existing
     * library entries, read chapters/episodes/novels, genres, and completions.
     */
    suspend fun syncLibraryStats() = withContext(Dispatchers.IO) {
        mutex.withLock {
            val rawLibrary = runCatching { getLibraryManga.await() }.getOrDefault(emptyList())
            val distinctLibrary = rawLibrary.distinctBy { it.id }

            var mLib = 0
            var aLib = 0
            var nLib = 0
            var mComp = 0
            var aComp = 0
            var nComp = 0
            var mReadDb = 0
            var aReadDb = 0
            var nReadDb = 0

            val uniqueGenres = linkedSetOf<String>()
            val uniqueSources = hashSetOf<Long>()
            var romance = 0
            var horror = 0
            var isekai = 0
            var sliceOfLife = 0
            var harem = 0
            var shonen = 0
            var darkFantasy = false
            var crybaby = false
            var deku = false
            var eren = false
            var lelouch = false
            var hasJojo = false
            var longManga = false
            var longNovel = false

            for (item in distinctLibrary) {
                val manga = item.manga
                uniqueSources.add(manga.source)
                val src = sourceManager.get(manga.source)
                val medium = classifySourceMedium(src, manga.title, manga.url)
                val readCnt = item.readCount.toInt().coerceAtLeast(0)
                val isCompleted = (item.totalChapters > 0 && item.unreadCount == 0L)

                when (medium) {
                    MEDIUM_ANIME -> {
                        aLib++
                        aReadDb += readCnt
                        if (isCompleted) aComp++
                    }
                    MEDIUM_NOVEL -> {
                        nLib++
                        nReadDb += readCnt
                        if (isCompleted) nComp++
                        if (readCnt >= 50 || item.totalChapters >= 100L) longNovel = true
                    }
                    else -> {
                        mLib++
                        mReadDb += readCnt
                        if (isCompleted) mComp++
                        if (readCnt >= 100 || item.totalChapters >= 200L) longManga = true
                    }
                }

                if (manga.title.contains("jojo", ignoreCase = true) || manga.title.contains("джоджо", ignoreCase = true)) {
                    hasJojo = true
                }

                val genres = manga.genre.orEmpty()
                var hasDark = false
                var hasFantasy = false
                for (g in genres) {
                    val clean = g.trim()
                    if (clean.isEmpty()) continue
                    uniqueGenres.add(clean.lowercase(Locale.ROOT))
                    if (matchesGenre(clean, ROMANCE_ALIASES)) romance++
                    if (matchesGenre(clean, HORROR_ALIASES)) horror++
                    if (matchesGenre(clean, ISEKAI_ALIASES)) isekai++
                    if (matchesGenre(clean, SLICE_ALIASES)) sliceOfLife++
                    if (matchesGenre(clean, HAREM_ALIASES)) harem++
                    if (matchesGenre(clean, SHONEN_ALIASES)) shonen++
                    if (matchesGenre(clean, DARK_FANTASY_ALIASES)) darkFantasy = true
                    if (matchesGenre(clean, DARK_HORROR_GROUP)) hasDark = true
                    if (matchesGenre(clean, FANTASY_GROUP)) hasFantasy = true
                    if (isCompleted && matchesGenre(clean, TRAGEDY_DRAMA_ALIASES)) crybaby = true
                    if (isCompleted && matchesGenre(clean, SUPERPOWER_ALIASES)) deku = true
                    if (isCompleted && matchesGenre(clean, MILITARY_ALIASES)) eren = true
                    if (isCompleted && matchesGenre(clean, PSYCHOLOGICAL_ALIASES)) lelouch = true
                }
                if (hasDark && hasFantasy) darkFantasy = true
            }

            // Also include pre-existing read chapters from non-library entries so Showcase matches all DB reads
            val nonLibRead = runCatching { mangaRepository?.getReadMangaNotInLibrary().orEmpty() }.getOrDefault(emptyList())
            val libIds = distinctLibrary.mapTo(HashSet()) { it.id }
            for (nonLib in nonLibRead) {
                if (nonLib.id in libIds) continue
                val chs = runCatching { getChaptersByMangaId?.await(nonLib.id).orEmpty() }.getOrDefault(emptyList())
                val cnt = chs.count { it.read }
                if (cnt <= 0) continue
                val src = sourceManager.get(nonLib.source)
                when (classifySourceMedium(src, nonLib.title, nonLib.url)) {
                    MEDIUM_ANIME -> aReadDb += cnt
                    MEDIUM_NOVEL -> nReadDb += cnt
                    else -> mReadDb += cnt
                }
            }

            val dbDurationMinutes = runCatching {
                ((getTotalReadDuration?.await() ?: 0L) / 60_000L).toInt().coerceAtLeast(0)
            }.getOrDefault(0)

            var cur = _state.value
            val updatedChaptersRead = maxOf(mReadDb, cur.chaptersRead)
            val updatedEpisodesWatched = maxOf(aReadDb, cur.episodesWatched)
            val updatedNovelsRead = maxOf(nReadDb, cur.novelChaptersRead)

            cur = cur.copy(
                libraryCount = distinctLibrary.size,
                mangaLibraryCount = mLib,
                animeLibraryCount = aLib,
                novelLibraryCount = nLib,
                mangaCompleted = mComp,
                animeCompleted = aComp,
                novelCompleted = nComp,
                chaptersRead = updatedChaptersRead,
                episodesWatched = updatedEpisodesWatched,
                novelChaptersRead = updatedNovelsRead,
                distinctGenresCount = uniqueGenres.size,
                distinctSourcesCount = uniqueSources.size,
                romanceCount = romance,
                horrorCount = horror,
                isekaiCount = isekai,
                sliceOfLifeCount = sliceOfLife,
                haremCount = harem,
                shonenCount = shonen,
                darkFantasyUnlocked = cur.darkFantasyUnlocked || darkFantasy,
                completedCrybaby = cur.completedCrybaby || crybaby,
                completedDeku = cur.completedDeku || deku,
                completedEren = cur.completedEren || eren,
                completedLelouch = cur.completedLelouch || lelouch,
                hasJojoInLibrary = cur.hasJojoInLibrary || hasJojo,
                longMangaReached = cur.longMangaReached || longManga,
                longNovelReached = cur.longNovelReached || longNovel,
                maxSessionMinutes = maxOf(cur.maxSessionMinutes, dbDurationMinutes),
            )
            if (enabledPref.get()) {
                val (evaluated, unlockedDefs) = evaluateUnlocksWithEvents(cur)
                persistState(evaluated)
                enqueueUnlocked(unlockedDefs)
            } else {
                persistState(cur)
            }
        }
    }

    fun recordFeatureEvent(block: (GamificationState) -> GamificationState) {
        if (!enabledPref.get() || basePreferences.incognitoMode.get()) return
        scope.launch {
            mutex.withLock {
                val updated = block(_state.value)
                val (evaluated, unlockedDefs) = evaluateUnlocksWithEvents(updated)
                persistState(evaluated)
                enqueueUnlocked(unlockedDefs)
            }
        }
    }

    fun onDownloadCompleted(count: Int = 1) = recordFeatureEvent { cur ->
        cur.copy(downloadsCount = cur.downloadsCount + count.coerceAtLeast(1))
    }

    fun onSearchUsed(advanced: Boolean = false) = recordFeatureEvent { cur ->
        cur.copy(
            searchCount = cur.searchCount + 1,
            advancedSearchCount = cur.advancedSearchCount + if (advanced) 1 else 0,
        )
    }

    fun onFilterUsed() = recordFeatureEvent { cur ->
        cur.copy(filterCount = cur.filterCount + 1)
    }

    fun onBackupCreated() = recordFeatureEvent { cur ->
        cur.copy(backupCount = cur.backupCount + 1)
    }

    fun onSettingsOpened() = recordFeatureEvent { cur ->
        cur.copy(settingsVisits = cur.settingsVisits + 1)
    }

    fun onStatsViewed() = recordFeatureEvent { cur ->
        cur.copy(statsVisits = cur.statsVisits + 1)
    }

    fun onThemeOrBackgroundChanged(backgroundStyleName: String = "") = recordFeatureEvent { cur ->
        cur.copy(
            themeChanges = cur.themeChanges + 1,
            voidBroadcastTriggered = cur.voidBroadcastTriggered || backgroundStyleName == "VOID_WEEPING_RED",
            auroraHeartTriggered = cur.auroraHeartTriggered || (backgroundStyleName == "AURORA_AMBIENT" && cur.currentStreak >= 1),
            latticeResonanceTriggered = cur.latticeResonanceTriggered || backgroundStyleName == "PNG_LATTICE_CITADEL",
        )
    }

    fun onPersistentClick() = recordFeatureEvent { cur ->
        cur.copy(persistentClicks = cur.persistentClicks + 1)
    }

    fun onSecretTabOpened() = recordFeatureEvent { cur ->
        if (cur.secretHallVisited) cur else cur.copy(secretHallVisited = true)
    }

    fun onQuoteOrBookmarkSaved() = recordFeatureEvent { cur ->
        cur.copy(quotesSaved = cur.quotesSaved + 1)
    }

    fun onReadingSessionMinutes(minutes: Int) = recordFeatureEvent { cur ->
        cur.copy(maxSessionMinutes = maxOf(cur.maxSessionMinutes, minutes))
    }

    fun onCrystalMemorialUnlocked() = recordFeatureEvent { cur ->
        cur.copy(crystalMemorialTriggered = true)
    }

    private fun evaluateUnlocksWithEvents(initial: GamificationState): Pair<GamificationState, List<AchievementDef>> {
        var cur = initial
        val unlocked = cur.unlockedAt.toMutableMap()
        val newlyUnlocked = mutableListOf<AchievementDef>()
        val now = System.currentTimeMillis()
        // Run 2 passes so meta achievements & rank-ups cascade properly in one evaluation
        repeat(2) {
            var passBonusXp = 0
            for (def in ACHIEVEMENTS) {
                if (unlocked.containsKey(def.id)) continue
                val progState = cur.copy(unlockedAt = unlocked)
                if (progressFor(def, progState) >= def.threshold) {
                    unlocked[def.id] = now
                    passBonusXp += def.xpReward
                    newlyUnlocked.add(def)
                }
            }
            cur = cur.copy(
                totalXp = cur.totalXp + passBonusXp,
                unlockedAt = unlocked.toMap(),
            )
        }
        return cur to newlyUnlocked
    }

    fun progressFor(def: AchievementDef, state: GamificationState): Int = when (def.id) {
        "first_chapter", "read_10_chapters", "read_50_chapters", "read_100_chapters", "read_500_chapters", "read_1000_chapters" -> state.chaptersRead
        "complete_1_manga", "complete_10_manga", "complete_50_manga" -> state.mangaCompleted
        "read_long_manga" -> if (state.longMangaReached) 1 else 0

        "first_novel_chapter", "read_10_novel_chapters", "read_50_novel_chapters", "read_100_novel_chapters", "read_500_novel_chapters", "read_1000_novel_chapters" -> state.novelChaptersRead
        "complete_1_novel", "complete_10_novel", "complete_50_novel" -> state.novelCompleted
        "read_long_novel" -> if (state.longNovelReached) 1 else 0
        "save_5_quotes" -> state.quotesSaved

        "first_episode", "watch_10_episodes", "watch_50_episodes", "watch_100_episodes", "watch_500_episodes", "watch_1000_episodes" -> state.episodesWatched
        "complete_1_anime", "complete_10_anime", "complete_50_anime" -> state.animeCompleted

        "genre_explorer", "genre_explorer_complete", "genre_explorer_ultimate" -> state.distinctGenresCount
        "week_warrior", "month_master", "season_champion", "yearly_devotee" -> maxOf(state.currentStreak, state.longestStreak)
        "library_collector", "library_hoarder", "library_titan", "library_god" -> state.libraryCount
        "content_master", "content_god", "content_overlord" -> state.chaptersRead + state.episodesWatched + state.novelChaptersRead

        "master_achiever", "achievement_hunter", "achievement_collector", "achievement_completionist" -> state.unlockedAt.size
        "balanced_fan", "hybrid_connoisseur", "perfect_balance" -> minOf(state.chaptersRead, state.episodesWatched)
        "trinity_initiate", "trinity_master", "trinity_legend" -> minOf(state.chaptersRead, state.episodesWatched, state.novelChaptersRead)
        "three_realms_collector", "secret_weeb_awakening" -> {
            if (def.id == "three_realms_collector") {
                minOf(state.mangaLibraryCount, state.animeLibraryCount, state.novelLibraryCount)
            } else {
                if (state.mangaLibraryCount > 0 && state.animeLibraryCount > 0 && state.novelLibraryCount > 0) state.libraryCount else 0
            }
        }
        "anime_novel_hybrid_bronze", "anime_novel_hybrid_silver", "anime_novel_hybrid_gold" -> minOf(state.episodesWatched, state.novelChaptersRead)
        "cross_media_champion_bronze", "cross_media_champion_silver", "cross_media_champion_gold" -> {
            val activeMedia = listOf(state.chaptersRead > 0, state.episodesWatched > 0, state.novelChaptersRead > 0).count { it }
            if (activeMedia >= 2) (state.chaptersRead + state.episodesWatched + state.novelChaptersRead) else 0
        }

        "event_horizon_cartographer" -> {
            val pM = (state.mangaLibraryCount.coerceAtMost(12) * 25) / 12
            val pA = (state.animeLibraryCount.coerceAtMost(12) * 25) / 12
            val pN = (state.novelLibraryCount.coerceAtMost(12) * 25) / 12
            val pS = (state.distinctSourcesCount.coerceAtMost(12) * 25) / 12
            pM + pA + pN + pS
        }
        "the_finisher" -> if (state.libraryCount >= 10) ((state.totalCompleted * 100) / state.libraryCount.coerceAtLeast(1)) else 0
        "the_closer" -> if (state.libraryCount >= 25) ((state.totalCompleted * 100) / state.libraryCount.coerceAtLeast(1)) else 0

        "romance_devotee" -> state.romanceCount
        "horror_aficionado" -> state.horrorCount
        "isekai_addict", "secret_isekai_truck" -> state.isekaiCount
        "slice_of_life_zen" -> state.sliceOfLifeCount

        "night_owl" -> if (state.nightOwlTriggered) 1 else 0
        "early_bird" -> if (state.earlyBirdTriggered) 1 else 0
        "marathon_reader" -> if (state.maxSessionMinutes >= 120) 1 else 0
        "reading_immersion_bronze", "reading_immersion_silver", "reading_immersion_gold", "reading_immersion_platinum" -> state.maxSessionMinutes

        "download_starter", "chapter_collector", "trophy_hunter" -> state.downloadsCount
        "search_user" -> state.searchCount
        "advanced_explorer" -> state.advancedSearchCount
        "filter_master" -> state.filterCount
        "backup_master" -> state.backupCount
        "settings_explorer" -> state.settingsVisits
        "stats_viewer" -> state.statsVisits
        "theme_changer" -> state.themeChanges
        "persistent_clicker" -> state.persistentClicks
        "secret_hall_unlocked" -> if (state.secretHallVisited) 1 else 0

        "secret_crybaby" -> if (state.completedCrybaby) 1 else 0
        "secret_harem_king" -> state.haremCount
        "secret_chad" -> if (state.chaptersRead >= 1000) 1 else 0
        "secret_shonen" -> state.shonenCount
        "secret_deku" -> if (state.completedDeku) 1 else 0
        "secret_eren" -> if (state.completedEren) 1 else 0
        "secret_lelouch" -> if (state.completedLelouch) 1 else 0
        "secret_saitama" -> if (state.mangaLibraryCount == 1 && state.animeLibraryCount == 1 && state.novelLibraryCount == 1) 1 else 0
        "secret_jojo" -> if (state.hasJojoInLibrary) 1 else 0
        "secret_onepiece" -> state.chaptersRead + state.novelChaptersRead
        "secret_goku" -> state.totalXp
        "secret_shadow_monarch" -> if (state.darkFantasyUnlocked) 1 else 0

        "rank_up_1", "rank_up_2", "rank_up_3", "rank_up_4", "rank_up_5",
        "rank_up_6", "rank_up_7", "rank_up_8", "rank_up_9", "rank_up_10" -> state.totalXp

        "time_paradox" -> if (state.timeParadoxTriggered) 1 else 0
        "void_broadcast_unlocked" -> if (state.voidBroadcastTriggered) 1 else 0
        "aurora_heart" -> if (state.auroraHeartTriggered) 1 else 0
        "lattice_resonance" -> if (state.latticeResonanceTriggered) 1 else 0
        "crystal_memorial_v1" -> if (state.crystalMemorialTriggered) 1 else 0
        else -> 0
    }

    suspend fun updateProfile(transform: (ShowcaseProfile) -> ShowcaseProfile) = withContext(Dispatchers.IO) {
        mutex.withLock {
            persistProfile(transform(_profile.value))
        }
    }

    suspend fun saveProfileImageDraft(uri: Uri, isBanner: Boolean): String? = withContext(Dispatchers.IO) {
        runCatching {
            val maxW = if (isBanner) 1280 else 512
            val maxH = if (isBanner) 512 else 512
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, bounds) }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@runCatching null

            var sample = 1
            while (bounds.outWidth / sample > maxW * 2 || bounds.outHeight / sample > maxH * 2) {
                sample *= 2
            }
            val opts = BitmapFactory.Options().apply { inSampleSize = sample }
            val decoded = app.contentResolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it, null, opts) }
                ?: return@runCatching null
            val scale = minOf(maxW.toFloat() / decoded.width, maxH.toFloat() / decoded.height, 1f)
            val finalBmp = if (scale < 1f) {
                Bitmap.createScaledBitmap(
                    decoded,
                    (decoded.width * scale).toInt().coerceAtLeast(1),
                    (decoded.height * scale).toInt().coerceAtLeast(1),
                    true,
                ).also { decoded.recycle() }
            } else {
                decoded
            }

            val dir = File(app.filesDir, "showcase").apply { mkdirs() }
            val prefix = if (isBanner) "draft_banner" else "draft_avatar"
            val file = File(dir, "${prefix}_${System.currentTimeMillis()}.png")
            file.outputStream().use { finalBmp.compress(Bitmap.CompressFormat.PNG, 90, it) }
            finalBmp.recycle()
            file.absolutePath
        }.getOrNull()
    }

    suspend fun discardDraftFile(path: String?) = withContext(Dispatchers.IO) {
        val current = _profile.value
        val trimmed = path?.trim().orEmpty()
        if (trimmed.isNotEmpty() && trimmed != current.avatarPath && trimmed != current.bannerPath) {
            runCatching { File(trimmed).delete() }
        }
    }

    suspend fun commitProfileChanges(
        displayName: String,
        bio: String,
        newAvatarPath: String,
        newBannerPath: String,
    ) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val current = _profile.value
            val dir = File(app.filesDir, "showcase").apply { mkdirs() }

            val resolvedAvatar = resolveCommittedImage(
                dir = dir,
                requestedPath = newAvatarPath,
                previousPath = current.avatarPath,
                prefix = "avatar",
            )
            val resolvedBanner = resolveCommittedImage(
                dir = dir,
                requestedPath = newBannerPath,
                previousPath = current.bannerPath,
                prefix = "banner",
            )

            persistProfile(
                current.copy(
                    displayName = displayName,
                    bio = bio,
                    avatarPath = resolvedAvatar,
                    bannerPath = resolvedBanner,
                ),
            )
        }
    }

    private fun resolveCommittedImage(
        dir: File,
        requestedPath: String,
        previousPath: String,
        prefix: String,
    ): String {
        if (requestedPath.isBlank()) {
            previousPath.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
            return ""
        }
        if (requestedPath == previousPath) {
            return previousPath
        }
        val src = File(requestedPath)
        if (!src.exists()) {
            return previousPath
        }
        val dest = File(dir, "${prefix}_${System.currentTimeMillis()}.png")
        val moved = if (src.renameTo(dest)) {
            true
        } else {
            runCatching { src.copyTo(dest, overwrite = true) }.isSuccess.also { ok ->
                if (ok) runCatching { src.delete() }
            }
        }
        if (!moved) return previousPath
        previousPath.takeIf { it.isNotBlank() && it != dest.absolutePath }?.let {
            runCatching { File(it).delete() }
        }
        return dest.absolutePath
    }

    suspend fun saveProfileImage(uri: Uri, isBanner: Boolean): String? = withContext(Dispatchers.IO) {
        val draftPath = saveProfileImageDraft(uri, isBanner) ?: return@withContext null
        mutex.withLock {
            val current = _profile.value
            val dir = File(app.filesDir, "showcase").apply { mkdirs() }
            val resolved = resolveCommittedImage(
                dir = dir,
                requestedPath = draftPath,
                previousPath = if (isBanner) current.bannerPath else current.avatarPath,
                prefix = if (isBanner) "banner" else "avatar",
            )
            val updated = if (isBanner) {
                current.copy(bannerPath = resolved)
            } else {
                current.copy(avatarPath = resolved)
            }
            persistProfile(updated)
            resolved
        }
    }

    suspend fun resetProfile() = withContext(Dispatchers.IO) {
        mutex.withLock {
            _profile.value.avatarPath.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
            _profile.value.bannerPath.takeIf { it.isNotBlank() }?.let { runCatching { File(it).delete() } }
            val dir = File(app.filesDir, "showcase")
            dir.listFiles()?.forEach { file ->
                if (file.name.startsWith("avatar") || file.name.startsWith("banner") || file.name.startsWith("draft_")) {
                    runCatching { file.delete() }
                }
            }
            persistProfile(ShowcaseProfile())
        }
    }

    companion object {
        private const val XP_PER_CHAPTER = 10
        private const val MAX_AWARDED_KEYS = 10000
        private const val MAX_STREAK_DATES = 400
        private const val MEDIUM_MANGA = 0
        private const val MEDIUM_ANIME = 1
        private const val MEDIUM_NOVEL = 2

        private val LEGACY_ID_MIGRATION = mapOf(
            "manga_completed_1" to "complete_1_manga",
            "manga_completed_10" to "complete_10_manga",
            "anime_completed_1" to "complete_1_anime",
            "anime_completed_10" to "complete_10_anime",
            "first_novel" to "first_novel_chapter",
            "read_25_novels" to "read_10_novel_chapters",
            "read_100_novels" to "read_100_novel_chapters",
            "novel_completed_1" to "complete_1_novel",
            "novel_completed_10" to "complete_10_novel",
            "library_100" to "library_collector",
            "trinity" to "trinity_initiate",
        )

        private val ROMANCE_ALIASES = setOf("romance", "romântico", "romantico", "романтика", "романс")
        private val HORROR_ALIASES = setOf("horror", "terror", "ужасы", "хоррор", "ужас")
        private val ISEKAI_ALIASES = setOf("isekai", "исекай", "исэкай", "другой мир", "reencarnação")
        private val SLICE_ALIASES = setOf("slice of life", "cotidiano", "повседневность")
        private val HAREM_ALIASES = setOf("harem", "harém", "гарем")
        private val SHONEN_ALIASES = setOf("shonen", "shounen", "сёнен", "сёнэн", "шонен")
        private val DARK_FANTASY_ALIASES = setOf("dark fantasy", "fantasia sombria", "тёмное фэнтези", "темное фэнтези")
        private val DARK_HORROR_GROUP = setOf("horror", "terror", "thriller", "psychological", "gore", "tragedy", "tragédia", "psicológico", "ужасы", "хоррор")
        private val FANTASY_GROUP = setOf("fantasy", "fantasia", "isekai", "magic", "adventure", "фэнтези", "фентези")
        private val TRAGEDY_DRAMA_ALIASES = setOf("tragedy", "tragédia", "drama", "трагедия", "драма")
        private val SUPERPOWER_ALIASES = setOf("super power", "superpower", "superpoderes", "суперсила", "сверхспособности")
        private val MILITARY_ALIASES = setOf("military", "militar", "военное", "армия")
        private val PSYCHOLOGICAL_ALIASES = setOf("psychological", "psicológico", "психологическое", "психология")

        private fun matchesGenre(raw: String, aliases: Set<String>): Boolean {
            val norm = raw.trim().lowercase(Locale.ROOT)
            return aliases.any { norm.contains(it) }
        }

        internal fun classifySourceMedium(src: Any?, title: String = "", url: String = ""): Int {
            val clsName = src?.javaClass?.name.orEmpty()
            return when {
                src is AnimeSource || clsName.contains("anime", ignoreCase = true) -> MEDIUM_ANIME
                src is INovelSource || clsName.contains("novel", ignoreCase = true) ||
                    url.endsWith(".epub", ignoreCase = true) -> MEDIUM_NOVEL
                else -> MEDIUM_MANGA
            }
        }

        fun computeCurrentStreak(
            activeDates: List<String>,
            today: LocalDate = LocalDate.now(),
        ): Int {
            if (activeDates.isEmpty()) return 0
            val set = activeDates.toHashSet()
            var cursor = if (today.format(DateTimeFormatter.ISO_LOCAL_DATE) in set) {
                today
            } else if (today.minusDays(1).format(DateTimeFormatter.ISO_LOCAL_DATE) in set) {
                today.minusDays(1)
            } else {
                return 0
            }
            var streak = 0
            while (cursor.format(DateTimeFormatter.ISO_LOCAL_DATE) in set) {
                streak++
                cursor = cursor.minusDays(1)
            }
            return streak
        }

        fun resolveBadgeDrawableRes(context: Context, badgeIcon: String?): Int {
            if (badgeIcon.isNullOrBlank()) return R.drawable.ic_badge_default
            val mapped = when (badgeIcon) {
                "cross" -> "ic_badge_cross"
                "rank" -> "ic_badge_rank"
                "immersion" -> "ic_badge_immersion"
                "hybrid" -> "ic_badge_hybrid"
                "trinity" -> "ic_reward_badge_trinity"
                else -> badgeIcon
            }
            val id = context.resources.getIdentifier(mapped, "drawable", context.packageName)
            return if (id != 0) id else R.drawable.ic_badge_default
        }

        /** Tadami XP curve: 100 * level^1.5 */
        fun xpForLevel(level: Int): Int {
            if (level <= 0) return 0
            return (100.0 * level.toDouble().pow(1.5)).toInt()
        }

        fun levelFromTotalXp(totalXp: Int): Int {
            var level = 1
            var spent = 0
            while (level < 200) {
                val need = xpForLevel(level + 1)
                if (spent + need > totalXp) break
                spent += need
                level++
            }
            return level
        }

        fun currentLevelProgressXp(totalXp: Int, level: Int): Int {
            var spent = 0
            for (lv in 2..level) {
                spent += xpForLevel(lv)
            }
            return (totalXp - spent).coerceAtLeast(0)
        }

        fun levelNameRes(level: Int): StringResource = when {
            level >= 50 -> MR.strings.gamification_level_mythic
            level >= 30 -> MR.strings.gamification_level_legend
            level >= 20 -> MR.strings.gamification_level_master
            level >= 12 -> MR.strings.gamification_level_expert
            level >= 6 -> MR.strings.gamification_level_veteran
            level >= 3 -> MR.strings.gamification_level_experienced
            else -> MR.strings.gamification_level_novice
        }

        val ACHIEVEMENTS: List<AchievementDef> = listOf(
            AchievementDef("first_chapter", AchievementCategory.MANGA, AchievementRarity.COMMON, MR.strings.ach_first_chapter_t_title, MR.strings.ach_first_chapter_t_desc, 1, 10, "ic_badge_first_chapter", isSecret = false, isHidden = false),
            AchievementDef("read_10_chapters", AchievementCategory.MANGA, AchievementRarity.COMMON, MR.strings.ach_read_10_chapters_t_title, MR.strings.ach_read_10_chapters_t_desc, 10, 25, "ic_badge_10_chapters", isSecret = false, isHidden = false),
            AchievementDef("read_50_chapters", AchievementCategory.MANGA, AchievementRarity.UNCOMMON, MR.strings.ach_read_50_chapters_t_title, MR.strings.ach_read_50_chapters_t_desc, 50, 75, "ic_badge_50_chapters", isSecret = false, isHidden = false),
            AchievementDef("read_100_chapters", AchievementCategory.MANGA, AchievementRarity.UNCOMMON, MR.strings.ach_read_100_chapters_t_title, MR.strings.ach_read_100_chapters_t_desc, 100, 100, "ic_badge_100_chapters", isSecret = false, isHidden = false),
            AchievementDef("read_500_chapters", AchievementCategory.MANGA, AchievementRarity.RARE, MR.strings.ach_read_500_chapters_t_title, MR.strings.ach_read_500_chapters_t_desc, 500, 250, "ic_badge_500_chapters", isSecret = false, isHidden = false),
            AchievementDef("read_1000_chapters", AchievementCategory.MANGA, AchievementRarity.EPIC, MR.strings.ach_read_1000_chapters_t_title, MR.strings.ach_read_1000_chapters_t_desc, 1000, 500, "ic_badge_1000_chapters", isSecret = false, isHidden = false),
            AchievementDef("complete_1_manga", AchievementCategory.MANGA, AchievementRarity.COMMON, MR.strings.ach_complete_1_manga_t_title, MR.strings.ach_complete_1_manga_t_desc, 1, 25, "ic_badge_complete_1_manga", isSecret = false, isHidden = false),
            AchievementDef("complete_10_manga", AchievementCategory.MANGA, AchievementRarity.UNCOMMON, MR.strings.ach_complete_10_manga_t_title, MR.strings.ach_complete_10_manga_t_desc, 10, 75, "ic_badge_complete_10_manga", isSecret = false, isHidden = false),
            AchievementDef("complete_50_manga", AchievementCategory.MANGA, AchievementRarity.RARE, MR.strings.ach_complete_50_manga_t_title, MR.strings.ach_complete_50_manga_t_desc, 50, 200, "ic_badge_complete_50_manga", isSecret = false, isHidden = false),
            AchievementDef("read_long_manga", AchievementCategory.MANGA, AchievementRarity.UNCOMMON, MR.strings.ach_read_long_manga_t_title, MR.strings.ach_read_long_manga_t_desc, 1, 100, "ic_badge_long_manga", isSecret = false, isHidden = false),
            AchievementDef("first_novel_chapter", AchievementCategory.NOVEL, AchievementRarity.COMMON, MR.strings.ach_first_novel_chapter_t_title, MR.strings.ach_first_novel_chapter_t_desc, 1, 10, "ic_badge_first_chapter", isSecret = false, isHidden = false),
            AchievementDef("read_10_novel_chapters", AchievementCategory.NOVEL, AchievementRarity.COMMON, MR.strings.ach_read_10_novel_chapters_t_title, MR.strings.ach_read_10_novel_chapters_t_desc, 10, 25, "ic_badge_10_chapters", isSecret = false, isHidden = false),
            AchievementDef("read_50_novel_chapters", AchievementCategory.NOVEL, AchievementRarity.UNCOMMON, MR.strings.ach_read_50_novel_chapters_t_title, MR.strings.ach_read_50_novel_chapters_t_desc, 50, 75, "ic_badge_50_chapters", isSecret = false, isHidden = false),
            AchievementDef("read_100_novel_chapters", AchievementCategory.NOVEL, AchievementRarity.UNCOMMON, MR.strings.ach_read_100_novel_chapters_t_title, MR.strings.ach_read_100_novel_chapters_t_desc, 100, 100, "ic_badge_100_chapters", isSecret = false, isHidden = false),
            AchievementDef("read_500_novel_chapters", AchievementCategory.NOVEL, AchievementRarity.RARE, MR.strings.ach_read_500_novel_chapters_t_title, MR.strings.ach_read_500_novel_chapters_t_desc, 500, 250, "ic_badge_500_chapters", isSecret = false, isHidden = false),
            AchievementDef("read_1000_novel_chapters", AchievementCategory.NOVEL, AchievementRarity.EPIC, MR.strings.ach_read_1000_novel_chapters_t_title, MR.strings.ach_read_1000_novel_chapters_t_desc, 1000, 500, "ic_badge_1000_chapters", isSecret = false, isHidden = false),
            AchievementDef("complete_1_novel", AchievementCategory.NOVEL, AchievementRarity.COMMON, MR.strings.ach_complete_1_novel_t_title, MR.strings.ach_complete_1_novel_t_desc, 1, 25, "ic_badge_complete_1_manga", isSecret = false, isHidden = false),
            AchievementDef("complete_10_novel", AchievementCategory.NOVEL, AchievementRarity.UNCOMMON, MR.strings.ach_complete_10_novel_t_title, MR.strings.ach_complete_10_novel_t_desc, 10, 75, "ic_badge_complete_10_manga", isSecret = false, isHidden = false),
            AchievementDef("complete_50_novel", AchievementCategory.NOVEL, AchievementRarity.RARE, MR.strings.ach_complete_50_novel_t_title, MR.strings.ach_complete_50_novel_t_desc, 50, 200, "ic_badge_complete_50_manga", isSecret = false, isHidden = false),
            AchievementDef("read_long_novel", AchievementCategory.NOVEL, AchievementRarity.UNCOMMON, MR.strings.ach_read_long_novel_t_title, MR.strings.ach_read_long_novel_t_desc, 1, 100, "ic_badge_long_manga", isSecret = false, isHidden = false),
            AchievementDef("first_episode", AchievementCategory.ANIME, AchievementRarity.COMMON, MR.strings.ach_first_episode_t_title, MR.strings.ach_first_episode_t_desc, 1, 10, "ic_badge_first_episode", isSecret = false, isHidden = false),
            AchievementDef("watch_10_episodes", AchievementCategory.ANIME, AchievementRarity.COMMON, MR.strings.ach_watch_10_episodes_t_title, MR.strings.ach_watch_10_episodes_t_desc, 10, 25, "ic_badge_10_episodes", isSecret = false, isHidden = false),
            AchievementDef("watch_50_episodes", AchievementCategory.ANIME, AchievementRarity.UNCOMMON, MR.strings.ach_watch_50_episodes_t_title, MR.strings.ach_watch_50_episodes_t_desc, 50, 75, "ic_badge_50_episodes", isSecret = false, isHidden = false),
            AchievementDef("watch_100_episodes", AchievementCategory.ANIME, AchievementRarity.UNCOMMON, MR.strings.ach_watch_100_episodes_t_title, MR.strings.ach_watch_100_episodes_t_desc, 100, 100, "ic_badge_100_episodes", isSecret = false, isHidden = false),
            AchievementDef("watch_500_episodes", AchievementCategory.ANIME, AchievementRarity.RARE, MR.strings.ach_watch_500_episodes_t_title, MR.strings.ach_watch_500_episodes_t_desc, 500, 250, "ic_badge_500_episodes", isSecret = false, isHidden = false),
            AchievementDef("watch_1000_episodes", AchievementCategory.ANIME, AchievementRarity.EPIC, MR.strings.ach_watch_1000_episodes_t_title, MR.strings.ach_watch_1000_episodes_t_desc, 1000, 500, "ic_badge_1000_episodes", isSecret = false, isHidden = false),
            AchievementDef("complete_1_anime", AchievementCategory.ANIME, AchievementRarity.COMMON, MR.strings.ach_complete_1_anime_t_title, MR.strings.ach_complete_1_anime_t_desc, 1, 25, "ic_badge_complete_1_anime", isSecret = false, isHidden = false),
            AchievementDef("complete_10_anime", AchievementCategory.ANIME, AchievementRarity.UNCOMMON, MR.strings.ach_complete_10_anime_t_title, MR.strings.ach_complete_10_anime_t_desc, 10, 75, "ic_badge_complete_10_anime", isSecret = false, isHidden = false),
            AchievementDef("complete_50_anime", AchievementCategory.ANIME, AchievementRarity.RARE, MR.strings.ach_complete_50_anime_t_title, MR.strings.ach_complete_50_anime_t_desc, 50, 200, "ic_badge_complete_50_anime", isSecret = false, isHidden = false),
            AchievementDef("genre_explorer", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_genre_explorer_t_title, MR.strings.ach_genre_explorer_t_desc, 5, 150, "ic_badge_genres", isSecret = false, isHidden = false),
            AchievementDef("genre_explorer_complete", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_genre_explorer_complete_t_title, MR.strings.ach_genre_explorer_complete_t_desc, 10, 300, "ic_badge_genre_master", isSecret = false, isHidden = false),
            AchievementDef("genre_explorer_ultimate", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_genre_explorer_ultimate_t_title, MR.strings.ach_genre_explorer_ultimate_t_desc, 20, 500, "ic_badge_genre_god", isSecret = false, isHidden = false),
            AchievementDef("week_warrior", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_week_warrior_t_title, MR.strings.ach_week_warrior_t_desc, 7, 200, "ic_badge_week_warrior", isSecret = false, isHidden = false),
            AchievementDef("month_master", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_month_master_t_title, MR.strings.ach_month_master_t_desc, 30, 500, "ic_badge_month_master", isSecret = false, isHidden = false),
            AchievementDef("season_champion", AchievementCategory.GENERAL, AchievementRarity.LEGENDARY, MR.strings.ach_season_champion_t_title, MR.strings.ach_season_champion_t_desc, 90, 1000, "ic_badge_season_champion", isSecret = false, isHidden = false),
            AchievementDef("yearly_devotee", AchievementCategory.GENERAL, AchievementRarity.MYTHIC, MR.strings.ach_yearly_devotee_t_title, MR.strings.ach_yearly_devotee_t_desc, 365, 2500, "ic_badge_yearly_devotee", isSecret = false, isHidden = false),
            AchievementDef("library_collector", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_library_collector_t_title, MR.strings.ach_library_collector_t_desc, 100, 150, "ic_badge_collector", isSecret = false, isHidden = false),
            AchievementDef("library_hoarder", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_library_hoarder_t_title, MR.strings.ach_library_hoarder_t_desc, 500, 400, "ic_badge_hoarder", isSecret = false, isHidden = false),
            AchievementDef("library_titan", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_library_titan_t_title, MR.strings.ach_library_titan_t_desc, 1000, 800, "ic_badge_titan", isSecret = false, isHidden = false),
            AchievementDef("library_god", AchievementCategory.GENERAL, AchievementRarity.LEGENDARY, MR.strings.ach_library_god_t_title, MR.strings.ach_library_god_t_desc, 5000, 1500, "ic_badge_library_god", isSecret = false, isHidden = false),
            AchievementDef("content_master", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_content_master_t_title, MR.strings.ach_content_master_t_desc, 1000, 500, "ic_badge_master", isSecret = false, isHidden = false),
            AchievementDef("content_god", AchievementCategory.GENERAL, AchievementRarity.LEGENDARY, MR.strings.ach_content_god_t_title, MR.strings.ach_content_god_t_desc, 5000, 1000, "ic_badge_content_god", isSecret = false, isHidden = false),
            AchievementDef("content_overlord", AchievementCategory.GENERAL, AchievementRarity.MYTHIC, MR.strings.ach_content_overlord_t_title, MR.strings.ach_content_overlord_t_desc, 10000, 2000, "ic_badge_overlord", isSecret = false, isHidden = false),
            AchievementDef("master_achiever", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_master_achiever_t_title, MR.strings.ach_master_achiever_t_desc, 10, 500, "ic_badge_master_achiever", isSecret = false, isHidden = false),
            AchievementDef("achievement_hunter", AchievementCategory.GENERAL, AchievementRarity.LEGENDARY, MR.strings.ach_achievement_hunter_t_title, MR.strings.ach_achievement_hunter_t_desc, 25, 1000, "ic_badge_hunter", isSecret = false, isHidden = false),
            AchievementDef("achievement_collector", AchievementCategory.GENERAL, AchievementRarity.MYTHIC, MR.strings.ach_achievement_collector_t_title, MR.strings.ach_achievement_collector_t_desc, 50, 2000, "ic_badge_collector_achievements", isSecret = false, isHidden = false),
            AchievementDef("achievement_completionist", AchievementCategory.GENERAL, AchievementRarity.MYTHIC, MR.strings.ach_achievement_completionist_t_title, MR.strings.ach_achievement_completionist_t_desc, 75, 5000, "ic_badge_completionist", isSecret = false, isHidden = false),
            AchievementDef("balanced_fan", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_balanced_fan_t_title, MR.strings.ach_balanced_fan_t_desc, 50, 200, "ic_badge_balanced_fan", isSecret = false, isHidden = false),
            AchievementDef("hybrid_connoisseur", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_hybrid_connoisseur_t_title, MR.strings.ach_hybrid_connoisseur_t_desc, 500, 500, "ic_badge_hybrid", isSecret = false, isHidden = false),
            AchievementDef("perfect_balance", AchievementCategory.GENERAL, AchievementRarity.LEGENDARY, MR.strings.ach_perfect_balance_t_title, MR.strings.ach_perfect_balance_t_desc, 1000, 1000, "ic_badge_perfect_balance", isSecret = false, isHidden = false),
            AchievementDef("night_owl", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_night_owl_t_title, MR.strings.ach_night_owl_t_desc, 1, 50, "ic_badge_night_owl", isSecret = false, isHidden = false),
            AchievementDef("early_bird", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_early_bird_t_title, MR.strings.ach_early_bird_t_desc, 1, 50, "ic_badge_early_bird", isSecret = false, isHidden = false),
            AchievementDef("marathon_reader", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_marathon_reader_t_title, MR.strings.ach_marathon_reader_t_desc, 1, 100, "ic_badge_marathon", isSecret = false, isHidden = false),
            AchievementDef("download_starter", AchievementCategory.GENERAL, AchievementRarity.COMMON, MR.strings.ach_download_starter_t_title, MR.strings.ach_download_starter_t_desc, 10, 25, "ic_badge_download_starter", isSecret = false, isHidden = false),
            AchievementDef("chapter_collector", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_chapter_collector_t_title, MR.strings.ach_chapter_collector_t_desc, 100, 100, "ic_badge_chapter_collector", isSecret = false, isHidden = false),
            AchievementDef("trophy_hunter", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_trophy_hunter_t_title, MR.strings.ach_trophy_hunter_t_desc, 500, 300, "ic_badge_trophy_hunter", isSecret = false, isHidden = false),
            AchievementDef("search_user", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_search_user_t_title, MR.strings.ach_search_user_t_desc, 25, 50, "ic_badge_search_user", isSecret = false, isHidden = false),
            AchievementDef("advanced_explorer", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_advanced_explorer_t_title, MR.strings.ach_advanced_explorer_t_desc, 50, 150, "ic_badge_advanced_explorer", isSecret = false, isHidden = false),
            AchievementDef("filter_master", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_filter_master_t_title, MR.strings.ach_filter_master_t_desc, 20, 50, "ic_badge_filter_master", isSecret = false, isHidden = false),
            AchievementDef("backup_master", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_backup_master_t_title, MR.strings.ach_backup_master_t_desc, 1, 100, "ic_badge_backup_master", isSecret = false, isHidden = false),
            AchievementDef("settings_explorer", AchievementCategory.GENERAL, AchievementRarity.COMMON, MR.strings.ach_settings_explorer_t_title, MR.strings.ach_settings_explorer_t_desc, 15, 25, "ic_badge_settings_explorer", isSecret = false, isHidden = false),
            AchievementDef("stats_viewer", AchievementCategory.GENERAL, AchievementRarity.COMMON, MR.strings.ach_stats_viewer_t_title, MR.strings.ach_stats_viewer_t_desc, 5, 25, "ic_badge_stats_viewer", isSecret = false, isHidden = false),
            AchievementDef("theme_changer", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_theme_changer_t_title, MR.strings.ach_theme_changer_t_desc, 10, 50, "ic_badge_theme_changer", isSecret = false, isHidden = false),
            AchievementDef("persistent_clicker", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_persistent_clicker_t_title, MR.strings.ach_persistent_clicker_t_desc, 10, 50, "ic_badge_persistent", isSecret = true, isHidden = true),
            AchievementDef("secret_hall_unlocked", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_secret_hall_unlocked_t_title, MR.strings.ach_secret_hall_unlocked_t_desc, 1, 125, "ic_badge_secret_eren", isSecret = true, isHidden = true),
            AchievementDef("secret_crybaby", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_secret_crybaby_t_title, MR.strings.ach_secret_crybaby_t_desc, 1, 100, "ic_badge_secret_crybaby", isSecret = true, isHidden = true),
            AchievementDef("secret_harem_king", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_secret_harem_king_t_title, MR.strings.ach_secret_harem_king_t_desc, 20, 150, "ic_badge_secret_harem", isSecret = true, isHidden = true),
            AchievementDef("secret_isekai_truck", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_secret_isekai_truck_t_title, MR.strings.ach_secret_isekai_truck_t_desc, 20, 150, "ic_badge_secret_isekai", isSecret = true, isHidden = true),
            AchievementDef("secret_chad", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_secret_chad_t_title, MR.strings.ach_secret_chad_t_desc, 1, 200, "ic_badge_secret_chad", isSecret = true, isHidden = true),
            AchievementDef("secret_shonen", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_secret_shonen_t_title, MR.strings.ach_secret_shonen_t_desc, 10, 300, "ic_badge_secret_shonen", isSecret = true, isHidden = true),
            AchievementDef("secret_deku", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_secret_deku_t_title, MR.strings.ach_secret_deku_t_desc, 1, 150, "ic_badge_secret_deku", isSecret = true, isHidden = true),
            AchievementDef("secret_eren", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_secret_eren_t_title, MR.strings.ach_secret_eren_t_desc, 1, 200, "ic_badge_secret_eren", isSecret = true, isHidden = true),
            AchievementDef("secret_lelouch", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_secret_lelouch_t_title, MR.strings.ach_secret_lelouch_t_desc, 1, 200, "ic_badge_secret_lelouch", isSecret = true, isHidden = true),
            AchievementDef("secret_saitama", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_secret_saitama_t_title, MR.strings.ach_secret_saitama_t_desc, 1, 150, "ic_badge_secret_saitama", isSecret = true, isHidden = true),
            AchievementDef("secret_jojo", AchievementCategory.SECRET, AchievementRarity.RARE, MR.strings.ach_secret_jojo_t_title, MR.strings.ach_secret_jojo_t_desc, 1, 200, "ic_badge_secret_jojo", isSecret = true, isHidden = true),
            AchievementDef("secret_onepiece", AchievementCategory.SECRET, AchievementRarity.EPIC, MR.strings.ach_secret_onepiece_t_title, MR.strings.ach_secret_onepiece_t_desc, 1000, 500, "ic_badge_secret_onepiece", isSecret = true, isHidden = true),
            AchievementDef("secret_goku", AchievementCategory.SECRET, AchievementRarity.EPIC, MR.strings.ach_secret_goku_t_title, MR.strings.ach_secret_goku_t_desc, 9000, 500, "ic_badge_secret_goku", isSecret = true, isHidden = true),
            AchievementDef("trinity_initiate", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_trinity_initiate_t_title, MR.strings.ach_trinity_initiate_t_desc, 25, 150, "trinity", isSecret = false, isHidden = false),
            AchievementDef("trinity_master", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_trinity_master_t_title, MR.strings.ach_trinity_master_t_desc, 200, 500, "trinity", isSecret = false, isHidden = false),
            AchievementDef("trinity_legend", AchievementCategory.GENERAL, AchievementRarity.LEGENDARY, MR.strings.ach_trinity_legend_t_title, MR.strings.ach_trinity_legend_t_desc, 1000, 1500, "trinity", isSecret = false, isHidden = false),
            AchievementDef("three_realms_collector", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_three_realms_collector_t_title, MR.strings.ach_three_realms_collector_t_desc, 10, 300, "three_realms", isSecret = false, isHidden = false),
            AchievementDef("event_horizon_cartographer", AchievementCategory.GENERAL, AchievementRarity.MYTHIC, MR.strings.ach_event_horizon_cartographer_t_title, MR.strings.ach_event_horizon_cartographer_t_desc, 100, 450, "ic_badge_secret_eren", isSecret = false, isHidden = false),
            AchievementDef("the_finisher", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_the_finisher_t_title, MR.strings.ach_the_finisher_t_desc, 50, 250, "finisher", isSecret = false, isHidden = false),
            AchievementDef("the_closer", AchievementCategory.GENERAL, AchievementRarity.LEGENDARY, MR.strings.ach_the_closer_t_title, MR.strings.ach_the_closer_t_desc, 90, 800, "closer", isSecret = false, isHidden = false),
            AchievementDef("romance_devotee", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_romance_devotee_t_title, MR.strings.ach_romance_devotee_t_desc, 15, 150, "romance", isSecret = false, isHidden = false),
            AchievementDef("horror_aficionado", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_horror_aficionado_t_title, MR.strings.ach_horror_aficionado_t_desc, 15, 150, "horror", isSecret = false, isHidden = false),
            AchievementDef("isekai_addict", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_isekai_addict_t_title, MR.strings.ach_isekai_addict_t_desc, 20, 200, "isekai", isSecret = false, isHidden = false),
            AchievementDef("slice_of_life_zen", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_slice_of_life_zen_t_title, MR.strings.ach_slice_of_life_zen_t_desc, 15, 150, "sliceoflife", isSecret = false, isHidden = false),
            AchievementDef("secret_shadow_monarch", AchievementCategory.SECRET, AchievementRarity.MYTHIC, MR.strings.ach_secret_shadow_monarch_t_title, MR.strings.ach_secret_shadow_monarch_t_desc, 1, 250, "shadow", isSecret = true, isHidden = true),
            AchievementDef("secret_weeb_awakening", AchievementCategory.SECRET, AchievementRarity.EPIC, MR.strings.ach_secret_weeb_awakening_t_title, MR.strings.ach_secret_weeb_awakening_t_desc, 50, 200, "weeb", isSecret = true, isHidden = true),
            AchievementDef("reading_immersion_bronze", AchievementCategory.GENERAL, AchievementRarity.COMMON, MR.strings.ach_reading_immersion_bronze_t_title, MR.strings.ach_reading_immersion_bronze_t_desc, 60, 150, "immersion", isSecret = false, isHidden = false),
            AchievementDef("reading_immersion_silver", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_reading_immersion_silver_t_title, MR.strings.ach_reading_immersion_silver_t_desc, 120, 300, "immersion", isSecret = false, isHidden = false),
            AchievementDef("reading_immersion_gold", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_reading_immersion_gold_t_title, MR.strings.ach_reading_immersion_gold_t_desc, 300, 500, "immersion", isSecret = false, isHidden = false),
            AchievementDef("reading_immersion_platinum", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_reading_immersion_platinum_t_title, MR.strings.ach_reading_immersion_platinum_t_desc, 600, 1000, "immersion", isSecret = false, isHidden = false),
            AchievementDef("anime_novel_hybrid_bronze", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_anime_novel_hybrid_bronze_t_title, MR.strings.ach_anime_novel_hybrid_bronze_t_desc, 25, 200, "hybrid", isSecret = false, isHidden = false),
            AchievementDef("anime_novel_hybrid_silver", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_anime_novel_hybrid_silver_t_title, MR.strings.ach_anime_novel_hybrid_silver_t_desc, 100, 500, "hybrid", isSecret = false, isHidden = false),
            AchievementDef("anime_novel_hybrid_gold", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_anime_novel_hybrid_gold_t_title, MR.strings.ach_anime_novel_hybrid_gold_t_desc, 500, 1000, "hybrid", isSecret = false, isHidden = false),
            AchievementDef("cross_media_champion_bronze", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_cross_media_champion_bronze_t_title, MR.strings.ach_cross_media_champion_bronze_t_desc, 50, 300, "cross", isSecret = false, isHidden = false),
            AchievementDef("cross_media_champion_silver", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_cross_media_champion_silver_t_title, MR.strings.ach_cross_media_champion_silver_t_desc, 500, 800, "cross", isSecret = false, isHidden = false),
            AchievementDef("cross_media_champion_gold", AchievementCategory.GENERAL, AchievementRarity.LEGENDARY, MR.strings.ach_cross_media_champion_gold_t_title, MR.strings.ach_cross_media_champion_gold_t_desc, 2000, 1500, "cross", isSecret = false, isHidden = false),
            AchievementDef("rank_up_1", AchievementCategory.GENERAL, AchievementRarity.COMMON, MR.strings.ach_rank_up_1_t_title, MR.strings.ach_rank_up_1_t_desc, 100, 0, "rank", isSecret = false, isHidden = false),
            AchievementDef("rank_up_2", AchievementCategory.GENERAL, AchievementRarity.COMMON, MR.strings.ach_rank_up_2_t_title, MR.strings.ach_rank_up_2_t_desc, 500, 0, "rank", isSecret = false, isHidden = false),
            AchievementDef("rank_up_3", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_rank_up_3_t_title, MR.strings.ach_rank_up_3_t_desc, 1000, 0, "rank", isSecret = false, isHidden = false),
            AchievementDef("rank_up_4", AchievementCategory.GENERAL, AchievementRarity.UNCOMMON, MR.strings.ach_rank_up_4_t_title, MR.strings.ach_rank_up_4_t_desc, 2500, 0, "rank", isSecret = false, isHidden = false),
            AchievementDef("rank_up_5", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_rank_up_5_t_title, MR.strings.ach_rank_up_5_t_desc, 5000, 0, "rank", isSecret = false, isHidden = false),
            AchievementDef("rank_up_6", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_rank_up_6_t_title, MR.strings.ach_rank_up_6_t_desc, 10000, 0, "rank", isSecret = false, isHidden = false),
            AchievementDef("rank_up_7", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_rank_up_7_t_title, MR.strings.ach_rank_up_7_t_desc, 25000, 0, "rank", isSecret = false, isHidden = false),
            AchievementDef("rank_up_8", AchievementCategory.GENERAL, AchievementRarity.EPIC, MR.strings.ach_rank_up_8_t_title, MR.strings.ach_rank_up_8_t_desc, 50000, 0, "rank", isSecret = false, isHidden = false),
            AchievementDef("rank_up_9", AchievementCategory.GENERAL, AchievementRarity.LEGENDARY, MR.strings.ach_rank_up_9_t_title, MR.strings.ach_rank_up_9_t_desc, 100000, 0, "rank", isSecret = false, isHidden = false),
            AchievementDef("rank_up_10", AchievementCategory.GENERAL, AchievementRarity.MYTHIC, MR.strings.ach_rank_up_10_t_title, MR.strings.ach_rank_up_10_t_desc, 250000, 0, "rank", isSecret = false, isHidden = false),
            AchievementDef("time_paradox", AchievementCategory.GENERAL, AchievementRarity.RARE, MR.strings.ach_time_paradox_t_title, MR.strings.ach_time_paradox_t_desc, 1, 150, "ic_badge_time_paradox", isSecret = true, isHidden = true),
            AchievementDef("void_broadcast_unlocked", AchievementCategory.GENERAL, AchievementRarity.MYTHIC, MR.strings.ach_void_broadcast_unlocked_t_title, MR.strings.ach_void_broadcast_unlocked_t_desc, 1, 999, "ic_badge_void_broadcast_red", isSecret = true, isHidden = true),
            AchievementDef("aurora_heart", AchievementCategory.SECRET, AchievementRarity.MYTHIC, MR.strings.ach_aurora_heart_t_title, MR.strings.ach_aurora_heart_t_desc, 1, 0, "ic_badge_aurora_heart", isSecret = true, isHidden = true),
            AchievementDef("lattice_resonance", AchievementCategory.SECRET, AchievementRarity.MYTHIC, MR.strings.ach_lattice_resonance_t_title, MR.strings.ach_lattice_resonance_t_desc, 1, 0, "ic_badge_lattice_resonance", isSecret = true, isHidden = true),
            AchievementDef("save_5_quotes", AchievementCategory.NOVEL, AchievementRarity.RARE, MR.strings.ach_save_5_quotes_t_title, MR.strings.ach_save_5_quotes_t_desc, 5, 150, "ic_badge_inkwell", isSecret = false, isHidden = true),
            AchievementDef("crystal_memorial_v1", AchievementCategory.SECRET, AchievementRarity.MYTHIC, MR.strings.ach_crystal_memorial_v1_t_title, MR.strings.ach_crystal_memorial_v1_t_desc, 1, 999, "ic_badge_crystal_memorial", isSecret = true, isHidden = true),
        )
    }
}
