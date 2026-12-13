package eu.kanade.domain.feed

import eu.kanade.tachiyomi.animesource.model.AnimeFilter
import eu.kanade.tachiyomi.source.model.Filter
import eu.kanade.tachiyomi.source.model.FilterList
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.Locale

data class FilterApplyReport(
    val appliedCount: Int,
    val missingFilters: List<String> = emptyList(),
    val clampedFilters: List<String> = emptyList(),
)

/**
 * Resilient, name+type-keyed JSON codec for source [FilterList] / [AnimeFilter] states.
 * Survives extension updates where filters are reordered, removed, renamed, or have options trimmed.
 */
object SourceFilterSerializer {

    @Serializable
    internal enum class Kind {
        CHECKBOX,
        TRISTATE,
        SELECT,
        TEXT,
        SORT,
        AUTOCOMPLETE,
    }

    @Serializable
    internal data class SavedFilterEntry(
        val path: String,
        val displayName: String,
        val kind: Kind,
        val boolValue: Boolean? = null,
        val intValue: Int? = null,
        val stringValue: String? = null,
        val sortIndex: Int? = null,
        val sortAscending: Boolean? = null,
        val listValue: List<String>? = null,
        val displaySummary: String = "",
    )

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    private fun normName(name: String): String =
        name.trim().lowercase(Locale.ROOT).replace(Regex("\\s+"), " ")

    fun serialize(filters: FilterList, defaults: FilterList? = null): String {
        val defaultMap = defaults?.let { collectLeafStates(it) }.orEmpty()
        val entries = mutableListOf<SavedFilterEntry>()
        collectSerializableEntries(
            items = filters.list,
            parentPath = "",
            defaultStates = defaultMap,
            out = entries,
        )
        return if (entries.isEmpty()) "" else json.encodeToString(entries)
    }

    fun hasActiveDifferences(current: FilterList, defaults: FilterList? = null): Boolean {
        return serialize(current, defaults).isNotBlank()
    }

    fun applyTo(target: FilterList, serializedJson: String): FilterApplyReport {
        val clean = serializedJson.trim()
        if (clean.isEmpty() || clean == "[]") {
            return FilterApplyReport(appliedCount = 0)
        }
        val saved = runCatching { json.decodeFromString<List<SavedFilterEntry>>(clean) }
            .getOrNull()
            ?: return FilterApplyReport(appliedCount = 0, missingFilters = listOf("Filtros salvos inválidos"))

        if (saved.isEmpty()) return FilterApplyReport(appliedCount = 0)

        val leafByPath = LinkedHashMap<String, Filter<*>>()
        val leafsByName = LinkedHashMap<String, MutableList<Filter<*>>>()
        indexLeaves(target.list, parentPath = "", byPath = leafByPath, byName = leafsByName)

        var applied = 0
        val missing = mutableListOf<String>()
        val clamped = mutableListOf<String>()

        for (entry in saved) {
            val candidate = leafByPath[entry.path]
                ?: leafsByName[normName(entry.displayName)]?.firstOrNull { matchesKind(it, entry.kind) }
            if (candidate == null || !matchesKind(candidate, entry.kind)) {
                missing += entry.displayName.ifBlank { entry.path }
                continue
            }
            val wasClamped = applyEntry(candidate, entry)
            applied++
            if (wasClamped) {
                clamped += entry.displayName.ifBlank { entry.path }
            }
        }

        return FilterApplyReport(
            appliedCount = applied,
            missingFilters = missing.distinct(),
            clampedFilters = clamped.distinct(),
        )
    }

    fun summarize(serializedJson: String, maxParts: Int = 3): String {
        val clean = serializedJson.trim()
        if (clean.isEmpty() || clean == "[]") return ""
        val saved = runCatching { json.decodeFromString<List<SavedFilterEntry>>(clean) }.getOrNull()
            ?: return ""
        val parts = saved.mapNotNull { entry ->
            entry.displaySummary.takeIf { it.isNotBlank() }
                ?: entry.displayName.takeIf { it.isNotBlank() }
        }.distinct()
        if (parts.isEmpty()) return ""
        val shown = parts.take(maxParts)
        val extra = parts.size - shown.size
        return if (extra > 0) "${shown.joinToString(" · ")} +$extra" else shown.joinToString(" · ")
    }

    private fun indexLeaves(
        items: List<*>,
        parentPath: String,
        byPath: MutableMap<String, Filter<*>>,
        byName: MutableMap<String, MutableList<Filter<*>>>,
    ) {
        for (raw in items) {
            val filter = raw as? Filter<*> ?: continue
            val keyName = normName(filter.name)
            val path = if (parentPath.isEmpty()) keyName else "$parentPath/$keyName"
            when (filter) {
                is Filter.Group<*> -> indexLeaves(filter.state, path, byPath, byName)
                is AnimeFilter.Group<*> -> indexLeaves(filter.state, path, byPath, byName)
                is Filter.Header, is Filter.Separator, is AnimeFilter.Header, is AnimeFilter.Separator -> Unit
                else -> {
                    byPath[path] = filter
                    byName.getOrPut(keyName) { mutableListOf() }.add(filter)
                }
            }
        }
    }

    private fun collectLeafStates(filters: FilterList): Map<String, Any?> {
        val out = LinkedHashMap<String, Any?>()
        fun walk(items: List<*>, parentPath: String) {
            for (raw in items) {
                val filter = raw as? Filter<*> ?: continue
                val keyName = normName(filter.name)
                val path = if (parentPath.isEmpty()) keyName else "$parentPath/$keyName"
                when (filter) {
                    is Filter.Group<*> -> walk(filter.state, path)
                    is AnimeFilter.Group<*> -> walk(filter.state, path)
                    is Filter.Header, is Filter.Separator, is AnimeFilter.Header, is AnimeFilter.Separator -> Unit
                    else -> out[path] = filter.state
                }
            }
        }
        walk(filters.list, "")
        return out
    }

    private fun collectSerializableEntries(
        items: List<*>,
        parentPath: String,
        defaultStates: Map<String, Any?>,
        out: MutableList<SavedFilterEntry>,
    ) {
        for (raw in items) {
            val filter = raw as? Filter<*> ?: continue
            val keyName = normName(filter.name)
            val path = if (parentPath.isEmpty()) keyName else "$parentPath/$keyName"
            when (filter) {
                is Filter.Group<*> -> collectSerializableEntries(filter.state, path, defaultStates, out)
                is AnimeFilter.Group<*> -> collectSerializableEntries(filter.state, path, defaultStates, out)
                is Filter.Header, is Filter.Separator, is AnimeFilter.Header, is AnimeFilter.Separator -> Unit
                else -> {
                    val hasDefault = defaultStates.containsKey(path)
                    val defaultState = defaultStates[path]
                    val isDifferent = if (hasDefault) {
                        filter.state != defaultState
                    } else {
                        !isNeutralDefault(filter)
                    }
                    if (!isDifferent) continue
                    toEntry(filter, path)?.let { out += it }
                }
            }
        }
    }

    private fun isNeutralDefault(filter: Filter<*>): Boolean = when (filter) {
        is Filter.CheckBox -> !filter.state
        is AnimeFilter.CheckBox -> !filter.state
        is Filter.TriState -> filter.state == Filter.TriState.STATE_IGNORE
        is AnimeFilter.TriState -> filter.state == AnimeFilter.TriState.STATE_IGNORE
        is Filter.Select<*> -> filter.state == 0
        is AnimeFilter.Select<*> -> filter.state == 0
        is Filter.Text -> filter.state.isBlank()
        is AnimeFilter.Text -> filter.state.isBlank()
        is Filter.Sort -> filter.state == null
        is AnimeFilter.Sort -> filter.state == null
        is AnimeFilter.AutoComplete -> filter.state.isEmpty()
        else -> true
    }

    private fun toEntry(filter: Filter<*>, path: String): SavedFilterEntry? = when (filter) {
        is Filter.CheckBox -> SavedFilterEntry(
            path = path,
            displayName = filter.name,
            kind = Kind.CHECKBOX,
            boolValue = filter.state,
            displaySummary = if (filter.state) filter.name else "Não ${filter.name}",
        )
        is AnimeFilter.CheckBox -> SavedFilterEntry(
            path = path,
            displayName = filter.name,
            kind = Kind.CHECKBOX,
            boolValue = filter.state,
            displaySummary = if (filter.state) filter.name else "Não ${filter.name}",
        )
        is Filter.TriState -> SavedFilterEntry(
            path = path,
            displayName = filter.name,
            kind = Kind.TRISTATE,
            intValue = filter.state,
            displaySummary = when (filter.state) {
                Filter.TriState.STATE_INCLUDE -> filter.name
                Filter.TriState.STATE_EXCLUDE -> "-${filter.name}"
                else -> ""
            },
        )
        is AnimeFilter.TriState -> SavedFilterEntry(
            path = path,
            displayName = filter.name,
            kind = Kind.TRISTATE,
            intValue = filter.state,
            displaySummary = when (filter.state) {
                AnimeFilter.TriState.STATE_INCLUDE -> filter.name
                AnimeFilter.TriState.STATE_EXCLUDE -> "-${filter.name}"
                else -> ""
            },
        )
        is Filter.Select<*> -> {
            val label = filter.values.getOrNull(filter.state)?.toString().orEmpty()
            SavedFilterEntry(
                path = path,
                displayName = filter.name,
                kind = Kind.SELECT,
                intValue = filter.state,
                stringValue = label,
                displaySummary = if (label.isNotBlank()) label else filter.name,
            )
        }
        is AnimeFilter.Select<*> -> {
            val label = filter.values.getOrNull(filter.state)?.toString().orEmpty()
            SavedFilterEntry(
                path = path,
                displayName = filter.name,
                kind = Kind.SELECT,
                intValue = filter.state,
                stringValue = label,
                displaySummary = if (label.isNotBlank()) label else filter.name,
            )
        }
        is Filter.Text -> SavedFilterEntry(
            path = path,
            displayName = filter.name,
            kind = Kind.TEXT,
            stringValue = filter.state,
            displaySummary = filter.state.trim().takeIf { it.isNotEmpty() } ?: "",
        )
        is AnimeFilter.Text -> SavedFilterEntry(
            path = path,
            displayName = filter.name,
            kind = Kind.TEXT,
            stringValue = filter.state,
            displaySummary = filter.state.trim().takeIf { it.isNotEmpty() } ?: "",
        )
        is Filter.Sort -> {
            val sel = filter.state
            val label = sel?.let { filter.values.getOrNull(it.index) }.orEmpty()
            SavedFilterEntry(
                path = path,
                displayName = filter.name,
                kind = Kind.SORT,
                sortIndex = sel?.index,
                sortAscending = sel?.ascending,
                stringValue = label,
                displaySummary = if (label.isNotBlank()) {
                    "$label ${if (sel?.ascending == true) "↑" else "↓"}"
                } else {
                    ""
                },
            )
        }
        is AnimeFilter.Sort -> {
            val sel = filter.state
            val label = sel?.let { filter.values.getOrNull(it.index) }.orEmpty()
            SavedFilterEntry(
                path = path,
                displayName = filter.name,
                kind = Kind.SORT,
                sortIndex = sel?.index,
                sortAscending = sel?.ascending,
                stringValue = label,
                displaySummary = if (label.isNotBlank()) {
                    "$label ${if (sel?.ascending == true) "↑" else "↓"}"
                } else {
                    ""
                },
            )
        }
        is AnimeFilter.AutoComplete -> SavedFilterEntry(
            path = path,
            displayName = filter.name,
            kind = Kind.AUTOCOMPLETE,
            listValue = filter.state,
            displaySummary = filter.state.take(2).joinToString(", "),
        )
        else -> null
    }

    private fun matchesKind(filter: Filter<*>, kind: Kind): Boolean = when (kind) {
        Kind.CHECKBOX -> filter is Filter.CheckBox || filter is AnimeFilter.CheckBox
        Kind.TRISTATE -> filter is Filter.TriState || filter is AnimeFilter.TriState
        Kind.SELECT -> filter is Filter.Select<*> || filter is AnimeFilter.Select<*>
        Kind.TEXT -> filter is Filter.Text || filter is AnimeFilter.Text
        Kind.SORT -> filter is Filter.Sort || filter is AnimeFilter.Sort
        Kind.AUTOCOMPLETE -> filter is AnimeFilter.AutoComplete
    }

    private fun applyEntry(filter: Filter<*>, entry: SavedFilterEntry): Boolean {
        var clamped = false
        when (filter) {
            is Filter.CheckBox -> filter.state = entry.boolValue ?: filter.state
            is AnimeFilter.CheckBox -> filter.state = entry.boolValue ?: filter.state
            is Filter.TriState -> {
                val raw = entry.intValue ?: Filter.TriState.STATE_IGNORE
                val valid = raw.coerceIn(0, 2)
                clamped = valid != raw
                filter.state = valid
            }
            is AnimeFilter.TriState -> {
                val raw = entry.intValue ?: AnimeFilter.TriState.STATE_IGNORE
                val valid = raw.coerceIn(0, 2)
                clamped = valid != raw
                filter.state = valid
            }
            is Filter.Select<*> -> {
                val maxIdx = (filter.values.size - 1).coerceAtLeast(0)
                val byLabel = entry.stringValue?.takeIf { it.isNotBlank() }?.let { lbl ->
                    filter.values.indexOfFirst { it.toString().equals(lbl, ignoreCase = true) }
                }?.takeIf { it >= 0 }
                val raw = byLabel ?: (entry.intValue ?: 0)
                val valid = raw.coerceIn(0, maxIdx)
                clamped = valid != raw && byLabel == null
                filter.state = valid
            }
            is AnimeFilter.Select<*> -> {
                val maxIdx = (filter.values.size - 1).coerceAtLeast(0)
                val byLabel = entry.stringValue?.takeIf { it.isNotBlank() }?.let { lbl ->
                    filter.values.indexOfFirst { it.toString().equals(lbl, ignoreCase = true) }
                }?.takeIf { it >= 0 }
                val raw = byLabel ?: (entry.intValue ?: 0)
                val valid = raw.coerceIn(0, maxIdx)
                clamped = valid != raw && byLabel == null
                filter.state = valid
            }
            is Filter.Text -> filter.state = entry.stringValue.orEmpty()
            is AnimeFilter.Text -> filter.state = entry.stringValue.orEmpty()
            is Filter.Sort -> {
                val rawIdx = entry.sortIndex
                if (rawIdx == null || filter.values.isEmpty()) {
                    filter.state = null
                } else {
                    val byLabel = entry.stringValue?.takeIf { it.isNotBlank() }?.let { lbl ->
                        filter.values.indexOfFirst { it.equals(lbl, ignoreCase = true) }
                    }?.takeIf { it >= 0 }
                    val idx = (byLabel ?: rawIdx).coerceIn(0, filter.values.lastIndex)
                    clamped = idx != rawIdx && byLabel == null
                    filter.state = Filter.Sort.Selection(idx, entry.sortAscending ?: false)
                }
            }
            is AnimeFilter.Sort -> {
                val rawIdx = entry.sortIndex
                if (rawIdx == null || filter.values.isEmpty()) {
                    filter.state = null
                } else {
                    val byLabel = entry.stringValue?.takeIf { it.isNotBlank() }?.let { lbl ->
                        filter.values.indexOfFirst { it.equals(lbl, ignoreCase = true) }
                    }?.takeIf { it >= 0 }
                    val idx = (byLabel ?: rawIdx).coerceIn(0, filter.values.lastIndex)
                    clamped = idx != rawIdx && byLabel == null
                    filter.state = AnimeFilter.Sort.Selection(idx, entry.sortAscending ?: false)
                }
            }
            is AnimeFilter.AutoComplete -> filter.state = entry.listValue.orEmpty()
            else -> Unit
        }
        return clamped
    }
}
