package eu.kanade.domain.sync

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.util.UUID

/**
 * Preferences for the cross-device library sync.
 *
 * Only the WebDAV backend ships today; the numeric provider value mirrors Komikku (0 = off,
 * 3 = WebDAV) so Google Drive and SyncYomi can be added without migrating the stored value.
 */
class SyncPreferences(
    private val preferenceStore: PreferenceStore,
) {

    fun syncService() = preferenceStore.getInt("pref_sync_service", SYNC_NONE)

    fun webDavUrl() = preferenceStore.getString("pref_sync_webdav_url", "")
    fun webDavFolder() = preferenceStore.getString("pref_sync_webdav_folder", "")
    fun webDavUsername() = preferenceStore.getString("pref_sync_webdav_username", "")
    fun webDavPassword() = preferenceStore.getString("pref_sync_webdav_password", "")

    // SyncYomi: self-hostable REST service used by TachiyomiSY.
    fun syncYomiHost() = preferenceStore.getString("pref_sync_syncyomi_host", "")
    fun syncYomiToken() = preferenceStore.getString("pref_sync_syncyomi_token", "")

    // S3-compatible object storage (AWS S3, Cloudflare R2, Backblaze B2, MinIO, ...).
    fun s3Endpoint() = preferenceStore.getString("pref_sync_s3_endpoint", "")
    fun s3Region() = preferenceStore.getString("pref_sync_s3_region", "auto")
    fun s3Bucket() = preferenceStore.getString("pref_sync_s3_bucket", "")
    fun s3AccessKey() = preferenceStore.getString("pref_sync_s3_access_key", "")
    fun s3SecretKey() = preferenceStore.getString("pref_sync_s3_secret_key", "")
    fun s3ObjectKey() = preferenceStore.getString("pref_sync_s3_object", "nox/nox_sync.proto")

    fun lastSyncTimestamp() = preferenceStore.getLong(Preference.appStateKey("pref_sync_last_timestamp"), 0L)
    fun lastSyncEtag() = preferenceStore.getString(Preference.appStateKey("pref_sync_webdav_etag"), "")

    /**
     * SHA-256 of the payload we last published. The server answers 304 when the remote copy did not
     * change, and that response says nothing about local edits, so the hash is what tells a no-op
     * sync apart from one that only has local changes to push.
     */
    fun lastPushedHash() = preferenceStore.getString(Preference.appStateKey("pref_sync_pushed_hash"), "")

    fun syncOnAppStart() = preferenceStore.getBoolean("pref_sync_on_app_start", false)

    /**
     * Off by default: every read would otherwise schedule a full backup and a round trip, which
     * measurably slows the app down while the user is reading. Manual and on-app-start syncs remain.
     */
    fun syncOnChapterRead() = preferenceStore.getBoolean("pref_sync_on_chapter_read", false)

    fun isEnabled(): Boolean = syncService().get() != SYNC_NONE

    /** Stable per-install identifier so two devices can be told apart in the merge. */
    fun uniqueDeviceID(): String {
        val pref = preferenceStore.getString(Preference.appStateKey("pref_sync_device_id"), "")
        return pref.get().ifBlank {
            UUID.randomUUID().toString().also(pref::set)
        }
    }

    companion object {
        const val SYNC_NONE = 0
        const val SYNC_GOOGLE_DRIVE = 1
        const val SYNC_SYNCYOMI = 2
        const val SYNC_WEBDAV = 3
        const val SYNC_S3 = 4
    }
}
