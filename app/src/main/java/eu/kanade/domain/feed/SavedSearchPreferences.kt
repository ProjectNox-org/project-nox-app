package eu.kanade.domain.feed

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.util.UUID

@Serializable
data class SavedSearch(
    val id: String,
    val sourceId: Long,
    val name: String,
    val query: String = "",
    val filtersJson: String = "",
)

/** Per-source saved search & filter presets shown on source browse and available in Feed. */
class SavedSearchPreferences(
    private val preferenceStore: PreferenceStore,
) {

    val raw: Preference<String> = preferenceStore.getString(KEY, "")

    fun all(): List<SavedSearch> {
        val value = raw.get()
        if (value.isBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<SavedSearch>>(value) }
            .getOrDefault(emptyList())
            .distinctBy { it.id }
    }

    fun forSource(sourceId: Long): List<SavedSearch> = all().filter { it.sourceId == sourceId }

    fun getById(id: String): SavedSearch? = all().firstOrNull { it.id == id }

    fun add(
        sourceId: Long,
        name: String,
        query: String = "",
        filtersJson: String = "",
    ): SavedSearch {
        val cleanQuery = query.trim()
        val cleanFilters = filtersJson.trim()
        val fallbackName = cleanQuery.ifBlank {
            SourceFilterSerializer.summarize(cleanFilters).ifBlank { "Filtro salvo" }
        }
        val entry = SavedSearch(
            id = UUID.randomUUID().toString(),
            sourceId = sourceId,
            name = name.trim().ifBlank { fallbackName },
            query = cleanQuery,
            filtersJson = cleanFilters,
        )
        raw.set(json.encodeToString(all() + entry))
        return entry
    }

    fun add(sourceId: Long, name: String, query: String): SavedSearch =
        add(sourceId = sourceId, name = name, query = query, filtersJson = "")

    fun update(
        id: String,
        name: String,
        query: String? = null,
        filtersJson: String? = null,
    ): SavedSearch? {
        var updatedItem: SavedSearch? = null
        val updated = all().map { existing ->
            if (existing.id != id) {
                existing
            } else {
                val nextQuery = query?.trim() ?: existing.query
                val nextFilters = filtersJson?.trim() ?: existing.filtersJson
                val fallbackName = nextQuery.ifBlank {
                    SourceFilterSerializer.summarize(nextFilters).ifBlank { existing.name }
                }
                existing.copy(
                    name = name.trim().ifBlank { fallbackName },
                    query = nextQuery,
                    filtersJson = nextFilters,
                ).also { updatedItem = it }
            }
        }
        if (updatedItem != null) {
            raw.set(json.encodeToString(updated))
        }
        return updatedItem
    }

    fun remove(id: String) {
        raw.set(json.encodeToString(all().filterNot { it.id == id }))
    }

    companion object {
        private const val KEY = "pref_saved_searches"

        private val json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}
