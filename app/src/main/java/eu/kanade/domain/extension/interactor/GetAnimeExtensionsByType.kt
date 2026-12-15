package eu.kanade.domain.extension.interactor

import eu.kanade.domain.extension.model.Extensions
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn

class GetAnimeExtensionsByType(
    private val preferences: SourcePreferences,
    private val extensionManager: ExtensionManager,
) {

    fun subscribe(): Flow<Extensions> {
        val showNsfwSources = preferences.contentRatingValue().allowsNsfw

        return combine(
            preferences.enabledAnimeLanguages.changes(),
            extensionManager.installedExtensionsFlow,
            extensionManager.untrustedExtensionsFlow,
            extensionManager.availableExtensionsFlow,
        ) { enabledLanguages, _installed, _untrusted, _available ->
            val (updates, installed) = _installed
                .filter { (showNsfwSources || !it.isNsfw) && isAnimeExtension(it) }
                .sortedWith(
                    compareBy<Extension.Installed> { !it.isObsolete }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                )
                .partition { it.hasUpdate }

            val untrusted = _untrusted.filter { isAnimeExtension(it) }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

            val available = _available
                .filter { extension ->
                    !isExtensionInstalledOrUntrustedForStore(
                        available = extension,
                        installedList = _installed,
                        untrustedList = _untrusted,
                        allAvailable = _available,
                    ) &&
                        (showNsfwSources || !extension.isNsfw) &&
                        isAnimeExtension(extension)
                }
                .flatMap { ext ->
                    val enabledNormalized = enabledLanguages.map(GetExtensionLanguages::normalizeLanguageCode).toSet()
                    val filteredSources = ext.sources.filter {
                        GetExtensionLanguages.normalizeLanguageCode(it.lang) in enabledNormalized
                    }
                    if (filteredSources.isNotEmpty()) {
                        filteredSources.map {
                            ext.copy(
                                name = if (ext.sources.size > 1) it.name else ext.name,
                                lang = it.lang,
                                pkgName = if (ext.sources.size > 1) "${ext.pkgName}-${it.id}" else ext.pkgName,
                                sources = listOf(it),
                            )
                        }
                    } else if (ext.sources.isEmpty() && GetExtensionLanguages.normalizeLanguageCode(ext.lang) in enabledNormalized) {
                        listOf(ext)
                    } else {
                        emptyList()
                    }
                }
                .sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.name })

            Extensions(updates, installed, available, untrusted)
        }.flowOn(Dispatchers.Default)
    }
}
