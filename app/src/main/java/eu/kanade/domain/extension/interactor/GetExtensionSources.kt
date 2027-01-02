package eu.kanade.domain.extension.interactor

import eu.kanade.domain.source.model.SourceFilterCategory
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

class GetExtensionSources(
    private val preferences: SourcePreferences,
) {

    fun subscribe(extension: Extension.Installed): Flow<List<ExtensionSourceItem>> {
        val isMultiSource = extension.sources.size > 1
        val isMultiLangSingleSource =
            isMultiSource && extension.sources.map { it.name }.distinct().size == 1
        val category = if (extension.isAnime) SourceFilterCategory.ANIME else SourceFilterCategory.MANGA

        return preferences.disabledSourcesFor(category).changes().map { disabledSources ->
            fun Source.isEnabled(): Boolean {
                if (id.toString() in disabledSources) return false
                if (extension.isAnime && id > 0L) {
                    val aliased = eu.kanade.tachiyomi.animesource.online.AnimeHttpSource.toAnimeSourceId(id)
                    if (aliased.toString() in disabledSources) return false
                }
                return true
            }

            extension.sources
                .map { source ->
                    ExtensionSourceItem(
                        source = source,
                        enabled = source.isEnabled(),
                        labelAsName = isMultiSource && !isMultiLangSingleSource,
                    )
                }
        }
    }
}

data class ExtensionSourceItem(
    val source: Source,
    val enabled: Boolean,
    val labelAsName: Boolean,
)
