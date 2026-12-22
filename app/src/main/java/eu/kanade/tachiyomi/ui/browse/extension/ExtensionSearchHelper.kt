package eu.kanade.tachiyomi.ui.browse.extension

import android.content.Context
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.ui.browse.source.SourceSearchMatcher
import eu.kanade.tachiyomi.util.system.LocaleHelper
import mihon.domain.extension.model.RepoFilterOption
import mihon.domain.extension.model.displayRepoName
import tachiyomi.i18n.MR
import tachiyomi.i18n.ext_installed
import tachiyomi.i18n.ext_updates_pending

internal object ExtensionSearchHelper {

    data class SearchKey(
        val normalizedBlob: String,
        val sourceIds: Set<Long>,
    )

    data class IndexedTuple(
        val updates: List<Extension.Installed>,
        val installed: List<Extension.Installed>,
        val available: List<Extension.Available>,
        val untrusted: List<Extension.Untrusted>,
        val keys: Map<String, SearchKey>,
    )

    data class GroupedResult(
        val items: Map<ExtensionUiModel.Header, List<ExtensionUiModel.Item>>,
        val updatesCount: Int,
        val availableRepos: List<RepoFilterOption>,
        val effectiveSelectedRepoUrl: String?,
    )

    fun downloadStateKey(extension: Extension): String {
        val canonical = ExtensionInstaller.canonicalPackageKey(extension.pkgName)
        val storeUrl = when (extension) {
            is Extension.Available -> extension.store.indexUrl
            is Extension.Installed -> extension.updateStoreIndexUrl ?: extension.resolvedStoreIndexUrl.orEmpty()
            is Extension.Untrusted -> extension.storeIndexUrl.orEmpty()
        }
        return "$canonical::$storeUrl"
    }

    private fun entryKey(extension: Extension): String {
        val repoPart = when (extension) {
            is Extension.Available -> extension.store.indexUrl
            is Extension.Installed -> extension.resolvedStoreIndexUrl.orEmpty()
            is Extension.Untrusted -> extension.storeIndexUrl.orEmpty()
        }
        return "${extension.javaClass.simpleName}:${extension.pkgName}:${extension.versionCode}:$repoPart"
    }

    fun buildKey(extension: Extension): SearchKey {
        val parts = ArrayList<String?>(8)
        val ids = HashSet<Long>(4)
        parts.add(extension.name)
        val canonicalPkgSlug = ExtensionInstaller.canonicalPackageKey(extension.pkgName)
            .substringAfterLast('.')
            .takeIf { it.isNotBlank() && it.toLongOrNull() == null }
        parts.add(canonicalPkgSlug)
        when (extension) {
            is Extension.Installed -> {
                for (source in extension.sources) {
                    runCatching { source.name }.getOrNull()?.let(parts::add)
                    runCatching { source.id }.getOrNull()?.let(ids::add)
                }
            }
            is Extension.Available -> {
                for (source in extension.sources) {
                    parts.add(source.name)
                    ids.add(source.id)
                }
            }
            is Extension.Untrusted -> {}
        }
        return SearchKey(
            normalizedBlob = SourceSearchMatcher.buildNormalizedBlob(*parts.toTypedArray()),
            sourceIds = ids,
        )
    }

    fun indexTuple(
        updates: List<Extension.Installed>,
        installed: List<Extension.Installed>,
        available: List<Extension.Available>,
        untrusted: List<Extension.Untrusted>,
    ): IndexedTuple {
        val total = updates.size + installed.size + available.size + untrusted.size
        val keys = HashMap<String, SearchKey>(total.coerceAtLeast(16))
        for (ext in updates) keys[entryKey(ext)] = buildKey(ext)
        for (ext in installed) keys[entryKey(ext)] = buildKey(ext)
        for (ext in available) keys[entryKey(ext)] = buildKey(ext)
        for (ext in untrusted) keys[entryKey(ext)] = buildKey(ext)
        return IndexedTuple(
            updates = updates,
            installed = installed,
            available = available,
            untrusted = untrusted,
            keys = keys,
        )
    }

    fun matches(extension: Extension, key: SearchKey?, terms: List<String>): Boolean {
        if (terms.isEmpty()) return true
        if (key == null) return false
        if (SourceSearchMatcher.matchesPreNormalized(key.normalizedBlob, terms)) return true
        return terms.any { term ->
            val idQuery = term.toLongOrNull() ?: return@any false
            idQuery in key.sourceIds
        }
    }

    fun extractRepoOptions(indexed: IndexedTuple): List<RepoFilterOption> {
        val seen = LinkedHashMap<String, RepoFilterOption>()
        fun addOption(url: String?, name: String?) {
            val cleanUrl = url?.takeIf { it.isNotBlank() } ?: return
            val cleanName = name?.takeIf { it.isNotBlank() } ?: cleanUrl
            seen.putIfAbsent(cleanUrl, RepoFilterOption(indexUrl = cleanUrl, displayName = cleanName))
        }
        for (ext in indexed.updates) {
            addOption(ext.resolvedStoreIndexUrl, ext.resolvedStoreName)
            addOption(ext.updateStoreIndexUrl, ext.updateStoreName)
        }
        for (ext in indexed.installed) {
            addOption(ext.resolvedStoreIndexUrl, ext.resolvedStoreName)
        }
        for (ext in indexed.untrusted) {
            addOption(ext.storeIndexUrl, ext.storeName)
        }
        for (ext in indexed.available) {
            addOption(ext.store.indexUrl, ext.resolvedStoreName)
        }
        return seen.values.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER) { it.displayName })
    }

    fun buildGroupedItemsWithRepos(
        context: Context,
        indexed: IndexedTuple,
        terms: List<String>,
        downloads: Map<String, InstallStep>,
        selectedRepoUrl: String? = null,
        groupByRepo: Boolean = false,
    ): GroupedResult {
        val repos = extractRepoOptions(indexed)
        val effectiveRepoUrl = selectedRepoUrl?.takeIf { url -> repos.any { it.indexUrl == url } }

        val matchesRepo: (Extension) -> Boolean = { ext ->
            if (effectiveRepoUrl == null) {
                true
            } else {
                when (ext) {
                    is Extension.Available -> ext.store.indexUrl == effectiveRepoUrl
                    is Extension.Installed ->
                        ext.resolvedStoreIndexUrl == effectiveRepoUrl ||
                            ext.updateStoreIndexUrl == effectiveRepoUrl
                    is Extension.Untrusted -> ext.storeIndexUrl == effectiveRepoUrl
                }
            }
        }

        val predicate: (Extension) -> Boolean = { ext ->
            matchesRepo(ext) && matches(ext, indexed.keys[entryKey(ext)], terms)
        }
        val toItem: (Extension) -> ExtensionUiModel.Item = { ext ->
            val step = downloads[downloadStateKey(ext)] ?: downloads[ext.pkgName] ?: InstallStep.Idle
            ExtensionUiModel.Item(ext, step)
        }
        val items = buildMap {
            val updates = indexed.updates.filter(predicate).map(toItem)
            if (updates.isNotEmpty()) {
                put(ExtensionUiModel.Header.Resource(MR.strings.ext_updates_pending), updates)
            }

            val installed = indexed.installed.filter(predicate).map(toItem)
            val untrusted = indexed.untrusted.filter(predicate).map(toItem)
            if (installed.isNotEmpty() || untrusted.isNotEmpty()) {
                put(ExtensionUiModel.Header.Resource(MR.strings.ext_installed), installed + untrusted)
            }

            val filteredAvailable = indexed.available.filter(predicate)
            if (filteredAvailable.isNotEmpty()) {
                if (groupByRepo) {
                    val repoLangGroups = filteredAvailable
                        .groupBy { ext ->
                            Triple(ext.store.indexUrl, ext.store.displayRepoName(), ext.lang)
                        }
                        .entries
                        .sortedWith(
                            compareBy<Map.Entry<Triple<String, String, String>, List<Extension.Available>>, String>(
                                String.CASE_INSENSITIVE_ORDER,
                            ) { it.key.second }
                                .thenBy(LocaleHelper.comparator) { it.key.third },
                        )
                    for ((key, exts) in repoLangGroups) {
                        val (_, repoName, lang) = key
                        val langLabel = LocaleHelper.getSourceDisplayName(lang, context)
                        put(
                            ExtensionUiModel.Header.Text("$repoName · $langLabel"),
                            exts.map(toItem),
                        )
                    }
                } else {
                    val languagesWithExtensions = filteredAvailable
                        .groupBy { it.lang }
                        .toSortedMap(LocaleHelper.comparator)
                        .map { (lang, exts) ->
                            ExtensionUiModel.Header.Text(LocaleHelper.getSourceDisplayName(lang, context)) to
                                exts.map(toItem)
                        }
                    putAll(languagesWithExtensions)
                }
            }
        }
        return GroupedResult(
            items = items,
            updatesCount = indexed.updates.size,
            availableRepos = repos,
            effectiveSelectedRepoUrl = effectiveRepoUrl,
        )
    }

    fun buildGroupedItems(
        context: Context,
        indexed: IndexedTuple,
        terms: List<String>,
        downloads: Map<String, InstallStep>,
        selectedRepoUrl: String? = null,
        groupByRepo: Boolean = false,
    ): Pair<Map<ExtensionUiModel.Header, List<ExtensionUiModel.Item>>, Int> {
        val result = buildGroupedItemsWithRepos(
            context = context,
            indexed = indexed,
            terms = terms,
            downloads = downloads,
            selectedRepoUrl = selectedRepoUrl,
            groupByRepo = groupByRepo,
        )
        return result.items to result.updatesCount
    }
}
