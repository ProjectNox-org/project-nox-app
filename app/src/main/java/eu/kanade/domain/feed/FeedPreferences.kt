package eu.kanade.domain.feed

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore

@Serializable
enum class FeedSectionKind {
    LATEST,
    POPULAR,
    SEARCH,
    SAVED_SEARCH,
}

/**
 * One configurable row of the discovery feed. The row is bound to a single source, mirroring
 * Komikku's feed management: the user picks the source, the kind of listing and, for saved
 * searches, the query.
 */
@Serializable
data class FeedSection(
    val id: String,
    val sourceId: Long,
    val sourceName: String,
    val media: String,
    val kind: FeedSectionKind,
    val query: String = "",
    val savedSearchId: String? = null,
    val savedSearchName: String? = null,
    val filtersJson: String = "",
)

/**
 * Persists the feed dashboard as a small JSON document. Keeping it in a single preference makes
 * add/remove/reorder atomic and avoids a schema migration for a purely user-interface feature.
 */
class FeedPreferences(
    private val preferenceStore: PreferenceStore,
) {

    val rawSections: Preference<String> = preferenceStore.getString(KEY, "")

    fun sections(): List<FeedSection> {
        val raw = rawSections.get()
        if (raw.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<FeedSection>>(raw) }
            .getOrDefault(emptyList())
            .distinctBy { it.id }
    }

    fun save(sections: List<FeedSection>) {
        rawSections.set(json.encodeToString(sections.distinctBy { it.id }))
    }

    fun add(section: FeedSection) {
        save(sections() + section)
    }

    fun remove(sectionId: String) {
        save(sections().filterNot { it.id == sectionId })
    }

    fun move(sectionId: String, delta: Int) {
        val current = sections().toMutableList()
        val index = current.indexOfFirst { it.id == sectionId }
        if (index < 0) return
        val target = (index + delta).coerceIn(0, current.lastIndex)
        if (target == index) return
        val item = current.removeAt(index)
        current.add(target, item)
        save(current)
    }

    fun replace(section: FeedSection) {
        save(sections().map { if (it.id == section.id) section else it })
    }

    companion object {
        private const val KEY = "pref_feed_sections"

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
