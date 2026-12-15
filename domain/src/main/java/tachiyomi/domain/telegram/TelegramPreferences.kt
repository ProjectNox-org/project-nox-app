package tachiyomi.domain.telegram

import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

class TelegramPreferences(
    preferenceStore: PreferenceStore,
) {
    val enableTelegramCloud: Preference<Boolean> = preferenceStore.getBoolean("pref_enable_telegram_cloud", false)
    
    // TODO(security): the bot token is stored in plain SharedPreferences. Move it to
    // EncryptedSharedPreferences once `androidx.security:security-crypto` is available
    // (it is not a dependency of this project yet, so no change is possible here).
    val botToken: Preference<String> = preferenceStore.getString("pref_telegram_bot_token", "")
    
    val chatId: Preference<String> = preferenceStore.getString("pref_telegram_chat_id", "")
    
    val deleteLocalAfterUpload: Preference<Boolean> = preferenceStore.getBoolean("pref_telegram_delete_after_upload", false)
    
    val restoreToLocalSource: Preference<Boolean> = preferenceStore.getBoolean("pref_telegram_restore_to_local", true)

    val lastIndexMessageId: Preference<Long> = preferenceStore.getLong("pref_telegram_index_msg_id", 0L)

    val extensionChannelsJson: Preference<String> = preferenceStore.getString("pref_telegram_extension_channels_v1", "")

    val extensionWorksJson: Preference<String> = preferenceStore.getString("pref_telegram_extension_works_v1", "")

    val extensionOrganizeMode: Preference<String> = preferenceStore.getString("pref_telegram_extension_organize_mode", "AUTO")

    val extensionWifiOnly: Preference<Boolean> = preferenceStore.getBoolean("pref_telegram_extension_wifi_only", true)

    val extensionSchemaVersion: Preference<Int> = preferenceStore.getInt("pref_telegram_extension_schema_ver", 0)

    val cloudVerifiedBotUsername: Preference<String> = preferenceStore.getString("pref_telegram_cloud_bot_username", "")

    val cloudSetupVerified: Preference<Boolean> = preferenceStore.getBoolean("pref_telegram_cloud_verified", false)

    val cloudStorageMode: Preference<String> = preferenceStore.getString("pref_telegram_cloud_mode", "BOT")

    val cloudPersonalChatId: Preference<String> = preferenceStore.getString("pref_telegram_cloud_personal_chat_id", "")

    val cloudHistoryJson: Preference<String> = preferenceStore.getString("pref_telegram_cloud_history_v1", "")

    // LocalSource <-> Telegram Cloud integration (disabled by default; strictly protects originals)
    val autoSyncLocalSourceToCloud: Preference<Boolean> = preferenceStore.getBoolean("pref_telegram_auto_sync_local_source", false)

    val localCloudUploadQueueJson: Preference<String> = preferenceStore.getString("pref_telegram_local_upload_queue_v1", "")

    val localCloudSyncedHashesJson: Preference<String> = preferenceStore.getString("pref_telegram_local_synced_hashes_v1", "")

    // Per-work forum/topic destination & clean upload filename preferences (Rodada 03.1)
    val cloudWorkDestinationsJson: Preference<String> = preferenceStore.getString("pref_telegram_cloud_work_destinations_v1", "[]")

    val cloudKnownTopicsJson: Preference<String> = preferenceStore.getString("pref_telegram_cloud_known_topics_v1", "[]")

    val cloudUploadNamingMode: Preference<String> = preferenceStore.getString("pref_telegram_cloud_naming_mode", "PRESERVE_ORIGINAL")

    val cloudUploadNamingTemplate: Preference<String> = preferenceStore.getString("pref_telegram_cloud_naming_template", "{title} - {chapter}.{ext}")

    val cloudTopicOrganizeMode: Preference<String> = preferenceStore.getString("pref_telegram_cloud_topic_mode", "MANUAL")

    val cloudTranslationUploadMode: Preference<String> = preferenceStore.getString("pref_telegram_cloud_translation_upload_mode", "TRANSLATED_WHEN_AUTO")

    val cloudChatIsForum: Preference<Boolean> = preferenceStore.getBoolean("pref_telegram_cloud_chat_is_forum", false)

    val cloudChatTitle: Preference<String> = preferenceStore.getString("pref_telegram_cloud_chat_title", "")

    val autoSyncMangaIds: Preference<Set<String>> = preferenceStore.getStringSet("pref_telegram_auto_sync_manga_ids", emptySet())

    fun isWorkAutoSyncEnabled(mangaId: Long): Boolean {
        return enableTelegramCloud.get() || mangaId.toString() in autoSyncMangaIds.get()
    }

    fun setWorkAutoSync(mangaId: Long, enabled: Boolean) {
        val idStr = mangaId.toString()
        val updated = autoSyncMangaIds.get().toMutableSet()
        if (enabled) updated.add(idStr) else updated.remove(idStr)
        autoSyncMangaIds.set(updated)
    }
}
