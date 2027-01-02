package eu.kanade.domain.source.interactor

import eu.kanade.domain.source.model.SourceFilterCategory
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.util.system.LocaleHelper
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Pins
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.repository.SourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.LocalSource
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class GetEnabledNovelSources(
    private val repository: SourceRepository = Injekt.get(),
    private val preferences: SourcePreferences = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val extensionManager: ExtensionManager = Injekt.get(),
) {

    fun subscribe(): Flow<List<Source>> {
        preferences.contentRatingValue()
        val langPref = preferences.installedSourceLanguages(SourceFilterCategory.NOVEL)
        val disabledPref = preferences.disabledSourcesFor(SourceFilterCategory.NOVEL)
        val sortPref = preferences.sourceSortMode(SourceFilterCategory.NOVEL)
        return combine(
            preferences.pinnedSources.changes(),
            langPref.changes(),
            disabledPref.changes(),
            sortPref.changes(),
            preferences.lastUsedSource.changes(),
            preferences.contentRating.changes(),
            extensionManager.nsfwSourceIdsFlow,
            repository.getSources(),
        ) { values ->
            @Suppress("UNCHECKED_CAST")
            val pinnedSourceIds = values[0] as Set<String>
            @Suppress("UNCHECKED_CAST")
            val enabledLanguages = values[1] as Set<String>
            @Suppress("UNCHECKED_CAST")
            val disabledSources = values[2] as Set<String>
            val sortMode = values[3] as String
            val lastUsedSource = values[4] as Long
            val ratingOrdinal = values[5] as Int
            @Suppress("UNCHECKED_CAST")
            val nsfwSourceIds = values[6] as Set<Long>
            @Suppress("UNCHECKED_CAST")
            val sources = values[7] as List<Source>
            val allowsNsfw = resolveAllowsNsfw(ratingOrdinal, preferences)
            formatEnabledNovelSources(
                sources = sources,
                pinnedSourceIds = pinnedSourceIds,
                enabledLanguages = enabledLanguages,
                disabledSources = disabledSources,
                sortMode = sortMode,
                lastUsedSource = lastUsedSource,
                allowsNsfw = allowsNsfw,
                nsfwSourceIds = nsfwSourceIds,
            )
        }
            .distinctUntilChanged()
    }

    fun snapshot(): List<Source> {
        val domainSources = sourceManager.getAll().map { src ->
            val clazz = src.javaClass
            val isNovel = src is eu.kanade.tachiyomi.novelsource.NovelSource ||
                src is eu.kanade.tachiyomi.source.INovelSource ||
                clazz.name.contains("novel", ignoreCase = true)
            Source(
                id = src.id,
                lang = src.lang,
                name = src.name,
                supportsLatest = (src as? eu.kanade.tachiyomi.source.CatalogueSource)?.supportsLatest ?: false,
                isStub = false,
                isNovel = isNovel,
                isAnime = false,
            )
        }
        return formatEnabledNovelSources(
            sources = domainSources,
            pinnedSourceIds = preferences.pinnedSources.get(),
            enabledLanguages = preferences.installedSourceLanguages(SourceFilterCategory.NOVEL).get(),
            disabledSources = preferences.disabledSourcesFor(SourceFilterCategory.NOVEL).get(),
            sortMode = preferences.sourceSortMode(SourceFilterCategory.NOVEL).get(),
            lastUsedSource = preferences.lastUsedSource.get(),
            allowsNsfw = preferences.contentRatingValue().allowsNsfw,
            nsfwSourceIds = extensionManager.nsfwSourceIdsFlow.value,
        )
    }

    private fun formatEnabledNovelSources(
        sources: List<Source>,
        pinnedSourceIds: Set<String>,
        enabledLanguages: Set<String>,
        disabledSources: Set<String>,
        sortMode: String,
        lastUsedSource: Long,
        allowsNsfw: Boolean,
        nsfwSourceIds: Set<Long>,
    ): List<Source> {
        val comparator = when (sortMode) {
            "name_desc" -> compareByDescending<Source, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
            "lang_asc" -> compareBy<Source, String>(LocaleHelper.comparator) { LocaleHelper.canonicalizeLanguageCode(it.lang) }
                .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name }
            else -> compareBy<Source, String>(String.CASE_INSENSITIVE_ORDER) { it.name }
        }
        val isBuiltIn: (Source) -> Boolean = {
            it.id == LocalSource.ID || it.id == eu.kanade.tachiyomi.source.TelegramSource.ID
        }
        return sources
            .filter { it.isNovel || isBuiltIn(it) }
            .filter { allowsNsfw || it.id !in nsfwSourceIds }
            .filter { isBuiltIn(it) || SourceLanguageMatcher.matchesInstalledSource(it.lang, enabledLanguages) }
            .filterNot { it.id.toString() in disabledSources }
            .distinctBy { it.id }
            .sortedWith(comparator)
            .flatMap {
                val flag = if ("${it.id}" in pinnedSourceIds) Pins.pinned else Pins.unpinned
                val source = it.copy(pin = flag)
                val toFlatten = mutableListOf(source)
                if (source.id == lastUsedSource) {
                    toFlatten.add(source.copy(isUsedLast = true, pin = source.pin - Pin.Actual))
                }
                toFlatten
            }
    }

    fun observeHiddenSummary(): Flow<HiddenSourcesSummary> {
        preferences.contentRatingValue()
        val langPref = preferences.installedSourceLanguages(SourceFilterCategory.NOVEL)
        val disabledPref = preferences.disabledSourcesFor(SourceFilterCategory.NOVEL)
        return combine(
            langPref.changes(),
            disabledPref.changes(),
            preferences.contentRating.changes(),
            extensionManager.nsfwSourceIdsFlow,
            repository.getSources(),
        ) { enabledLanguages, disabledSources, ratingOrdinal, nsfwSourceIds, sources ->
            computeHiddenSourcesSummary(
                categorySources = sources.filter { it.isNovel },
                enabledLanguages = enabledLanguages,
                disabledSources = disabledSources,
                allowsNsfw = resolveAllowsNsfw(ratingOrdinal, preferences),
                nsfwSourceIds = nsfwSourceIds,
            )
        }.distinctUntilChanged()
    }
}
