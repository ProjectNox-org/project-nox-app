package eu.kanade.domain.extension.interactor

import eu.kanade.domain.extension.model.Extensions
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.ExtensionManager
import eu.kanade.tachiyomi.extension.model.Extension
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOn

class GetExtensionsByType(
    private val preferences: SourcePreferences,
    private val extensionManager: ExtensionManager,
) {

    fun subscribe(): Flow<Extensions> {
        val showNsfwSources = preferences.contentRatingValue().allowsNsfw

        return combine(
            preferences.enabledLanguages.changes(),
            extensionManager.installedExtensionsFlow,
            extensionManager.untrustedExtensionsFlow,
            extensionManager.availableExtensionsFlow,
        ) { enabledLanguages, _installed, _untrusted, _available ->
            val (updates, installed) = _installed
                .filter { (showNsfwSources || !it.isNsfw) && !isAnimeExtension(it) }
                .sortedWith(
                    compareBy<Extension.Installed> { !it.isObsolete }
                        .thenBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                )
                .partition { it.hasUpdate }

            val untrusted = _untrusted.filter { !isAnimeExtension(it) }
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
                        !isAnimeExtension(extension)
                }
                .flatMap { ext ->
                    val enabledNormalized = enabledLanguages.map(GetExtensionLanguages::normalizeLanguageCode).toSet()
                    ext.sources.filter { GetExtensionLanguages.normalizeLanguageCode(it.lang) in enabledNormalized }
                        .map {
                            ext.copy(
                                name = it.name,
                                lang = it.lang,
                                pkgName = "${ext.pkgName}-${it.id}",
                                sources = listOf(it),
                            )
                        }
                }
                .sortedWith(
                    compareBy(String.CASE_INSENSITIVE_ORDER) { it.name },
                )

            Extensions(updates, installed, available, untrusted)
        }.flowOn(Dispatchers.Default)
    }
}

internal fun isAnimeExtension(extension: Extension): Boolean {
    if (extension.isAnime) return true
    if (extension.pkgName.contains("animeextension") ||
        extension.pkgName.startsWith("eu.kanade.tachiyomi.animeextension")
    ) {
        return true
    }
    if (extension is Extension.Installed &&
        extension.sources.any {
            it is eu.kanade.tachiyomi.animesource.AnimeSource ||
                it.javaClass.name.contains("anime", ignoreCase = true)
        }
    ) {
        return true
    }
    return false
}

internal fun isExtensionInstalledOrUntrustedForStore(
    available: Extension.Available,
    installedList: List<Extension.Installed>,
    untrustedList: List<Extension.Untrusted>,
    allAvailable: List<Extension.Available>,
): Boolean {
    val installedMatch = installedList.firstOrNull { it.pkgName == available.pkgName }
    if (installedMatch != null) {
        val installedStoreUrl = installedMatch.resolvedStoreIndexUrl
        if (!installedStoreUrl.isNullOrBlank()) {
            return installedStoreUrl == available.store.indexUrl
        }
        val repoCountForPkg = allAvailable.count { it.pkgName == available.pkgName }
        return repoCountForPkg <= 1 && installedMatch.versionCode == available.versionCode
    }
    val untrustedMatch = untrustedList.firstOrNull { it.pkgName == available.pkgName }
    if (untrustedMatch != null) {
        val untrustedStoreUrl = untrustedMatch.storeIndexUrl
        if (!untrustedStoreUrl.isNullOrBlank()) {
            return untrustedStoreUrl == available.store.indexUrl
        }
        val repoCountForPkg = allAvailable.count { it.pkgName == available.pkgName }
        return repoCountForPkg <= 1
    }
    return false
}
