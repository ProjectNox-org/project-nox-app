package tachiyomi.domain.discord

import tachiyomi.core.common.preference.PreferenceStore

/**
 * Preferences for authorized Discord Rich Presence (disabled by default; strictly uses user-supplied
 * Discord Application ID + OAuth2 PKCE / authorized companion bridge — never selfbots or token scraping).
 */
class DiscordPreferences(
    private val preferenceStore: PreferenceStore,
) {
    fun enabled() = preferenceStore.getBoolean("nox_discord_rpc_enabled", false)
    fun applicationId() = preferenceStore.getString("nox_discord_application_id", "")
    fun oauthAccessToken() = preferenceStore.getString("nox_discord_oauth_token", "")
    fun discordUsername() = preferenceStore.getString("nox_discord_username", "")
    fun discordAvatarUrl() = preferenceStore.getString("nox_discord_avatar_url", "")
    fun discordAccountsJson() = preferenceStore.getString("nox_discord_accounts_v1", "[]")
    fun discordStatus() = preferenceStore.getInt("nox_discord_status", 1) // -1=DND, 0=Idle, 1=Online
    fun discordCustomMessage() = preferenceStore.getString("nox_discord_custom_message", "")
    fun useChapterTitles() = preferenceStore.getBoolean("nox_discord_use_chapter_titles", false)
    fun companionEndpointUrl() = preferenceStore.getString("nox_discord_companion_endpoint", "")

    fun showManga() = preferenceStore.getBoolean("nox_discord_show_manga", true)
    fun showAnime() = preferenceStore.getBoolean("nox_discord_show_anime", true)
    fun showNovel() = preferenceStore.getBoolean("nox_discord_show_novel", true)
    fun showAppNavigation() = preferenceStore.getBoolean("nox_discord_show_app_navigation", true)

    fun showTitle() = preferenceStore.getBoolean("nox_discord_show_title", true)
    fun showProgress() = preferenceStore.getBoolean("nox_discord_show_progress", true)
    fun showCover() = preferenceStore.getBoolean("nox_discord_show_cover", true)
    fun showTimestamp() = preferenceStore.getBoolean("nox_discord_show_timestamp", true)
    fun hideNsfw() = preferenceStore.getBoolean("nox_discord_hide_nsfw", true)
    fun nsfwProtectionMode() = preferenceStore.getString("nox_discord_nsfw_mode", "HIDE_COMPLETELY")
    fun nsfwWorkOverridesJson() = preferenceStore.getString("nox_discord_nsfw_overrides_v1", "{}")
    fun presenceStyle() = preferenceStore.getString("nox_discord_presence_style", "NOX_SIGNATURE")
    fun hideInIncognito() = preferenceStore.getBoolean("nox_discord_hide_incognito", true)
    fun freezeTimerOnPause() = preferenceStore.getBoolean("nox_discord_freeze_timer_pause", true)
    fun coverBackdropStyle() = preferenceStore.getString("nox_discord_cover_backdrop_style", "AMBIENT_BLUR")
}
