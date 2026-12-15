package eu.kanade.domain.source.interactor

import eu.kanade.domain.source.service.SourcePreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import tachiyomi.domain.source.model.Pin
import tachiyomi.domain.source.model.Pins
import tachiyomi.domain.source.model.Source
import tachiyomi.domain.source.repository.SourceRepository
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.source.local.isLocal
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

class GetEnabledSources(
    private val repository: SourceRepository,
    private val preferences: SourcePreferences,
    private val sourceManager: SourceManager = Injekt.get(),
) {

    fun subscribe(): Flow<List<Source>> {
        return combine(
            preferences.pinnedSources.changes(),
            preferences.enabledLanguages.changes(),
            preferences.disabledSources.changes(),
            preferences.lastUsedSource.changes(),
            repository.getSources(),
        ) { pinnedSourceIds, enabledLanguages, disabledSources, lastUsedSource, sources ->
            formatEnabledSources(
                sources = sources,
                pinnedSourceIds = pinnedSourceIds,
                enabledLanguages = enabledLanguages,
                disabledSources = disabledSources,
                lastUsedSource = lastUsedSource,
            )
        }
            .distinctUntilChanged()
    }

    /**
     * Immediate synchronous snapshot from already-registered in-memory sources (LocalSource,
     * TelegramSource, and any loaded extensions) so UI renders native sources on frame 1.
     */
    fun snapshot(): List<Source> {
        val domainSources = sourceManager.getAll().map { src ->
            val clazz = src.javaClass
            val isAnime = src is eu.kanade.tachiyomi.animesource.AnimeSource ||
                clazz.name.contains("anime", ignoreCase = true)
            val isNovel = src is eu.kanade.tachiyomi.novelsource.NovelSource ||
                src is eu.kanade.tachiyomi.source.INovelSource ||
                clazz.name.contains("novel", ignoreCase = true)
            Source(
                id = src.id,
                lang = src.lang,
                name = src.name,
                supportsLatest = false,
                isStub = false,
                isNovel = isNovel,
                isAnime = isAnime,
            )
        }
        return formatEnabledSources(
            sources = domainSources,
            pinnedSourceIds = preferences.pinnedSources.get(),
            enabledLanguages = preferences.enabledLanguages.get(),
            disabledSources = preferences.disabledSources.get(),
            lastUsedSource = preferences.lastUsedSource.get(),
        )
    }

    private fun formatEnabledSources(
        sources: List<Source>,
        pinnedSourceIds: Set<String>,
        enabledLanguages: Set<String>,
        disabledSources: Set<String>,
        lastUsedSource: Long,
    ): List<Source> {
        val enabledCanonical = enabledLanguages
            .map { eu.kanade.tachiyomi.util.system.LocaleHelper.canonicalizeLanguageCode(it) }
            .toSet()
        return sources
            .filter { !it.isNovel && !it.isAnime }
            .filter {
                val canonLang = eu.kanade.tachiyomi.util.system.LocaleHelper.canonicalizeLanguageCode(it.lang)
                canonLang in enabledCanonical || it.isLocal() || it.id == 9876543210L
            }
            .filterNot { it.id.toString() in disabledSources }
            .distinctBy { it.id }
            .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })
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
}
