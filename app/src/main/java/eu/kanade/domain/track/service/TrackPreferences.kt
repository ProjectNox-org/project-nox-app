package eu.kanade.domain.track.service

import eu.kanade.domain.track.model.AutoTrackState
import eu.kanade.tachiyomi.data.track.Tracker
import eu.kanade.tachiyomi.data.track.anilist.Anilist
import eu.kanade.tachiyomi.data.track.mangabaka.MangaBaka
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.preference.getEnum

class TrackPreferences(
    private val preferenceStore: PreferenceStore,
) {

    fun trackUsername(tracker: Tracker) = preferenceStore.getString(
        Preference.privateKey("pref_mangasync_username_${tracker.id}"),
        "",
    )

    fun trackDisplayUsername(tracker: Tracker) = preferenceStore.getString(
        Preference.privateKey("pref_mangasync_displayname_${tracker.id}"),
        "",
    )

    fun trackPassword(tracker: Tracker) = preferenceStore.getString(
        Preference.privateKey("pref_mangasync_password_${tracker.id}"),
        "",
    )

    fun trackAuthExpired(tracker: Tracker) = preferenceStore.getBoolean(
        Preference.privateKey("pref_tracker_auth_expired_${tracker.id}"),
        false,
    )

    fun setCredentials(tracker: Tracker, username: String, password: String) {
        trackUsername(tracker).set(username)
        trackPassword(tracker).set(password)
        trackAuthExpired(tracker).set(false)
    }

    fun trackToken(tracker: Tracker) = preferenceStore.getString(Preference.privateKey("track_token_${tracker.id}"), "")

    val anilistScoreType: Preference<String> = preferenceStore.getString("anilist_score_type", Anilist.POINT_10)

    val mangabakaScoreType: Preference<String> = preferenceStore.getString("mangabaka_score_type", MangaBaka.STEP_1)

    val autoUpdateTrack: Preference<Boolean> = preferenceStore.getBoolean("pref_auto_update_manga_sync_key", true)

    val autoUpdateTrackOnMarkRead: Preference<AutoTrackState> = preferenceStore.getEnum(
        "pref_auto_update_manga_on_mark_read",
        AutoTrackState.ALWAYS,
    )

    val autoSyncChapterProgressFromTrackers: Preference<Boolean> = preferenceStore.getBoolean(
        "pref_auto_sync_chapter_progress_from_trackers",
        true,
    )

    val trackerChapterSyncWatermarks: Preference<String> = preferenceStore.getString(
        Preference.appStateKey("tracker_chapter_sync_watermarks"),
        "{}",
    )

    val ranobeDbMarkChaptersAsRead: Preference<Boolean> = preferenceStore.getBoolean("ranobedb_mark_chapters_read", true)

    val ranobeDbSyncReadingList: Preference<Boolean> = preferenceStore.getBoolean("ranobedb_sync_reading_list", true)

    val novelListMarkChaptersAsRead: Preference<Boolean> = preferenceStore.getBoolean("novellist_mark_chapters_read", true)

    val novelListSyncReadingList: Preference<Boolean> = preferenceStore.getBoolean("novellist_sync_reading_list", true)

    val novelUpdatesMarkChaptersAsRead: Preference<Boolean> = preferenceStore.getBoolean("novelupdates_mark_chapters_read", true)

    val novelUpdatesSyncReadingList: Preference<Boolean> = preferenceStore.getBoolean("novelupdates_sync_reading_list", true)

    val novelUpdatesUseCustomListMapping: Preference<Boolean> = preferenceStore.getBoolean("novelupdates_use_custom_list_mapping", false)

    val novelUpdatesCustomListMapping: Preference<String> = preferenceStore.getString("novelupdates_custom_list_mapping", "{}")
}
