package eu.kanade.domain.extension.interactor

import eu.kanade.domain.extension.model.Extensions
import eu.kanade.domain.source.model.ContentRating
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
        preferences.contentRatingValue()

        return combine(
            preferences.enabledLanguages.changes(),
            preferences.contentRating.changes(),
            extensionManager.installedExtensionsFlow,
            extensionManager.untrustedExtensionsFlow,
            extensionManager.availableExtensionsFlow,
        ) { enabledLanguages, ratingOrdinal, _installed, _untrusted, _available ->
            val showNsfwSources = ContentRating.entries.getOrElse(ratingOrdinal) {
                preferences.contentRatingValue()
            }.allowsNsfw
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
        extension.sources.any { it is eu.kanade.tachiyomi.animesource.AnimeSource }
    ) {
        return true
    }
    return false
}

internal fun signaturesCompatibleForStore(
    installedSignatureHash: String,
    isDebuggable: Boolean,
    availableStoreSigningKey: String,
    resolvedStoreIndexUrl: String?,
    availableStoreIndexUrl: String,
    allAvailableForPkg: List<Extension.Available>,
): Boolean {
    if (isDebuggable) return false
    val instSig = installedSignatureHash.trim().lowercase()
    val storeSig = availableStoreSigningKey.trim().lowercase()
    if (storeSig.isNotEmpty()) {
        if (instSig.isEmpty() || instSig != storeSig) return false
        if (!resolvedStoreIndexUrl.isNullOrBlank()) {
            return resolvedStoreIndexUrl == availableStoreIndexUrl
        }
        val matchingSigRepos = allAvailableForPkg.filter {
            it.store.signingKey.trim().lowercase() == storeSig
        }
        return matchingSigRepos.size <= 1
    }
    return !resolvedStoreIndexUrl.isNullOrBlank() && resolvedStoreIndexUrl == availableStoreIndexUrl
}

internal fun isExtensionInstalledOrUntrustedForStore(
    available: Extension.Available,
    installedList: List<Extension.Installed>,
    untrustedList: List<Extension.Untrusted>,
    allAvailable: List<Extension.Available>,
): Boolean {
    val allForPkg = allAvailable.filter { it.pkgName == available.pkgName }
    val installedMatch = installedList.firstOrNull { it.pkgName == available.pkgName }
    if (installedMatch != null) {
        return signaturesCompatibleForStore(
            installedSignatureHash = installedMatch.signatureHash,
            isDebuggable = installedMatch.isDebuggable,
            availableStoreSigningKey = available.store.signingKey,
            resolvedStoreIndexUrl = installedMatch.resolvedStoreIndexUrl,
            availableStoreIndexUrl = available.store.indexUrl,
            allAvailableForPkg = allForPkg,
        )
    }
    val untrustedMatch = untrustedList.firstOrNull { it.pkgName == available.pkgName }
    if (untrustedMatch != null) {
        return signaturesCompatibleForStore(
            installedSignatureHash = untrustedMatch.signatureHash,
            isDebuggable = untrustedMatch.isDebuggable,
            availableStoreSigningKey = available.store.signingKey,
            resolvedStoreIndexUrl = untrustedMatch.storeIndexUrl,
            availableStoreIndexUrl = available.store.indexUrl,
            allAvailableForPkg = allForPkg,
        )
    }
    return false
}
