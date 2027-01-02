package eu.kanade.domain.library

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

@Serializable
data class UpdateErrorEntry(
    val mangaId: Long,
    val title: String,
    val sourceName: String,
    val message: String,
    val timestamp: Long,
)

/**
 * Persists the entries whose last library update failed. Keeping this out of the notification
 * lets the user revisit the failures later, retry a single entry or clear the list.
 */
class UpdateErrorPreferences(
    private val preferenceStore: PreferenceStore,
) {

    val raw: Preference<String> = preferenceStore.getString(KEY, "")

    fun all(): List<UpdateErrorEntry> {
        val value = raw.get()
        if (value.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<UpdateErrorEntry>>(value) }
            .getOrDefault(emptyList())
    }

    fun replace(entries: List<UpdateErrorEntry>) {
        raw.set(json.encodeToString(entries.associateBy { it.mangaId }.values.toList().take(MAX_ENTRIES)))
    }

    fun remove(mangaId: Long) {
        replace(all().filterNot { it.mangaId == mangaId })
    }

    fun removeAll(mangaIds: Collection<Long>) {
        if (mangaIds.isEmpty()) return
        val idSet = mangaIds.toHashSet()
        replace(all().filterNot { it.mangaId in idSet })
    }

    fun clear() {
        raw.delete()
    }

    companion object {
        private const val KEY = "pref_update_errors"
        private const val MAX_ENTRIES = 200

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
