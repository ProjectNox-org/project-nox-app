package eu.kanade.tachiyomi.extension

import android.content.Context
import android.graphics.drawable.Drawable
import android.util.LruCache
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import eu.kanade.domain.extension.interactor.TrustExtension
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.api.ExtensionApi
import eu.kanade.tachiyomi.extension.api.ExtensionUpdateNotifier
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.extension.model.LoadResult
import eu.kanade.tachiyomi.extension.util.ExtensionInstallReceiver
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import eu.kanade.tachiyomi.extension.util.ExtensionLoader
import eu.kanade.tachiyomi.extension.util.ExtensionOriginStore
import eu.kanade.tachiyomi.util.system.toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.model.displayRepoName
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.source.model.StubSource
import tachiyomi.i18n.MR
import tachiyomi.i18n.extension_api_error
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Locale

/**
 * The manager of extensions installed as another apk which extend the available sources. It handles
 * the retrieval of remotely available extensions as well as installing, updating and removing them.
 * To avoid malicious distribution, every extension must be signed and it will only be loaded if its
 * signature is trusted, otherwise the user will be prompted with a warning to trust it before being
 * loaded.
 */
class ExtensionManager(
    private val context: Context,
    private val preferences: SourcePreferences = Injekt.get(),
    private val trustExtension: TrustExtension = Injekt.get(),
    private val extensionStoreRepository: ExtensionStoreRepository = Injekt.get(),
) {

    val scope = CoroutineScope(SupervisorJob())

    private val _isInitialized = MutableStateFlow(false)
    val isInitialized: StateFlow<Boolean> = _isInitialized.asStateFlow()

    /**
     * API where all the available extensions can be found.
     */
    private val api = ExtensionApi()

    /**
     * The installer which installs, updates and uninstalls the extensions.
     */
    private val installer by lazy {
        ExtensionInstaller(
            context = context,
            onPrivateExtensionInstalled = ::handlePrivateExtensionInstalled,
        )
    }

    private val iconMap = java.util.concurrent.ConcurrentHashMap<String, Drawable>()
    private val sourceIdToPkgCache = java.util.concurrent.ConcurrentHashMap<Long, String>()
    private val sourceIconBitmapCache = LruCache<Long, ImageBitmap>(128)
    private val missingSourceIconIds = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()
    private val availableRefreshMutex = kotlinx.coroutines.sync.Mutex()

    @Volatile
    private var cachedConfiguredStores: List<ExtensionStore> = emptyList()

    private val installedExtensionMapFlow = MutableStateFlow(emptyMap<String, Extension.Installed>())
    val installedExtensionsFlow = installedExtensionMapFlow.mapExtensions(scope)

    private val availableExtensionMapFlow = MutableStateFlow(emptyMap<String, Extension.Available>())
    val availableExtensionsFlow = availableExtensionMapFlow.mapExtensions(scope)

    private val untrustedExtensionMapFlow = MutableStateFlow(emptyMap<String, Extension.Untrusted>())
    val untrustedExtensionsFlow = untrustedExtensionMapFlow.mapExtensions(scope)

    init {
        scope.launch(kotlinx.coroutines.Dispatchers.IO) {
            initExtensions()
        }
        installedExtensionMapFlow
            .let { flow ->
                scope.launch {
                    flow.collect { missingSourceIconIds.clear() }
                }
            }
        scope.launch {
            runCatching {
                extensionStoreRepository.getAllAsFlow().collect { stores ->
                    cachedConfiguredStores = stores
                }
            }
        }
        ExtensionInstallReceiver(InstallationListener()).register(context)
    }

    private var subLanguagesEnabledOnFirstRun = preferences.enabledLanguages.isSet()

    fun getExtensionPackage(sourceId: Long): String? {
        sourceIdToPkgCache[sourceId]?.let { return it }
        val altAnimeId = if (sourceId > 0L) sourceId or Long.MIN_VALUE else sourceId
        return installedExtensionsFlow.value.find { extension ->
            extension.sources.any {
                try {
                    it.id == sourceId || (altAnimeId != sourceId && it.id == altAnimeId)
                } catch (_: Throwable) {
                    false
                }
            }
        }
            ?.pkgName
            ?.also { sourceIdToPkgCache[sourceId] = it }
    }

    fun getCachedSourceIconBitmap(sourceId: Long): ImageBitmap? = sourceIconBitmapCache.get(sourceId)

    fun getSourceIconBitmap(sourceId: Long): ImageBitmap? {
        sourceIconBitmapCache.get(sourceId)?.let { return it }
        if (sourceId in missingSourceIconIds) return null
        val drawable = getAppIconForSource(sourceId)
        if (drawable == null) {
            if (_isInitialized.value) {
                missingSourceIconIds.add(sourceId)
            }
            return null
        }
        return runCatching {
            drawable.toBitmap(width = 64, height = 64).asImageBitmap()
        }.getOrNull()?.also { sourceIconBitmapCache.put(sourceId, it) }
    }

    fun getExtensionPackageAsFlow(sourceId: Long): Flow<String?> {
        val altAnimeId = if (sourceId > 0L) sourceId or Long.MIN_VALUE else sourceId
        return installedExtensionsFlow.map { extensions ->
            extensions.find { extension ->
                extension.sources.any {
                    try {
                        it.id == sourceId || (altAnimeId != sourceId && it.id == altAnimeId)
                    } catch (_: Throwable) {
                        false
                    }
                }
            }
                ?.pkgName
        }
    }

    fun getAppIconForSource(sourceId: Long): Drawable? {
        val pkgName = getExtensionPackage(sourceId) ?: return null

        return iconMap[pkgName] ?: runCatching {
            ExtensionLoader.getExtensionPackageInfoFromPkgName(context, pkgName)?.applicationInfo
                ?.loadIcon(context.packageManager)
        }.getOrNull()?.also { iconMap[pkgName] = it }
    }

    private var availableExtensionsSourcesData: Map<Long, StubSource> = emptyMap()

    private fun setupAvailableExtensionsSourcesDataMap(extensions: List<Extension.Available>) {
        if (extensions.isEmpty()) return
        availableExtensionsSourcesData = extensions
            .flatMap { ext -> ext.sources.map { it.toStubSource() } }
            .associateBy { it.id }
    }

    fun getSourceData(id: Long) = availableExtensionsSourcesData[id]

    /**
     * Loads and registers the installed extensions.
     */
    private suspend fun initExtensions() {
        cachedConfiguredStores = runCatching { extensionStoreRepository.getAll() }.getOrDefault(emptyList())
        val extensions = try {
            ExtensionLoader.loadExtensions(context)
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to load extensions during initialization" }
            emptyList()
        }

        val successExtensions = extensions
            .filterIsInstance<LoadResult.Success>()
            .associate { it.extension.pkgName to it.extension }

        successExtensions.values.forEach { ext ->
            ext.sources.forEach { src ->
                runCatching { sourceIdToPkgCache[src.id] = ext.pkgName }
            }
        }

        installedExtensionMapFlow.value = successExtensions

        untrustedExtensionMapFlow.value = extensions
            .filterIsInstance<LoadResult.Untrusted>()
            .associate { it.extension.pkgName to it.extension }

        _isInitialized.value = true
    }

    /**
     * Finds the available extensions in the [api] and updates [availableExtensionMapFlow].
     * Coalesces concurrent callers so BrowseTab sub-tabs never fetch/parse catalogs twice in parallel.
     */
    suspend fun findAvailableExtensions() = availableRefreshMutex.withLock {
        val extensions: List<Extension.Available> = try {
            api.findExtensions()
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e)
            withUIContext { context.toast(MR.strings.extension_api_error) }
            return@withLock
        }

        val deduplicatedExtensions = deduplicateAvailableExtensionsByStore(extensions)

        enableAdditionalSubLanguages(deduplicatedExtensions)

        availableExtensionMapFlow.value = deduplicatedExtensions.associateBy {
            availableExtensionKey(it.pkgName, it.store.indexUrl)
        }
        updatedInstalledExtensionsStatuses(deduplicatedExtensions)
        setupAvailableExtensionsSourcesDataMap(deduplicatedExtensions)
    }

    /**
     * Enables the additional sub-languages in the app first run. This addresses
     * the issue where users still need to enable some specific languages even when
     * the device language is inside that major group. As an example, if a user
     * has a zh device language, the app will also enable zh-Hans and zh-Hant.
     *
     * If the user have already changed the enabledLanguages preference value once,
     * the new languages will not be added to respect the user enabled choices.
     */
    private fun enableAdditionalSubLanguages(extensions: List<Extension.Available>) {
        if (subLanguagesEnabledOnFirstRun || extensions.isEmpty()) {
            return
        }

        // Use the source lang as some aren't present on the extension level.
        val availableLanguages = extensions
            .flatMap(Extension.Available::sources)
            .distinctBy(Extension.Available.Source::lang)
            .map(Extension.Available.Source::lang)

        val deviceLanguage = Locale.getDefault().language
        val defaultLanguages = preferences.enabledLanguages.defaultValue()
        val languagesToEnable = availableLanguages.filter {
            it != deviceLanguage && it.startsWith(deviceLanguage)
        }

        preferences.enabledLanguages.set(defaultLanguages + languagesToEnable)
        subLanguagesEnabledOnFirstRun = true
    }

    /**
     * Sets the update field of the installed extensions with the given [availableExtensions].
     *
     * @param availableExtensions The list of extensions given by the [api].
     */
    private suspend fun updatedInstalledExtensionsStatuses(availableExtensions: List<Extension.Available>) {
        if (availableExtensions.isEmpty()) {
            preferences.extensionUpdatesCount.set(0)
            return
        }

        val configuredStores = cachedConfiguredStores.ifEmpty {
            runCatching { extensionStoreRepository.getAll() }.getOrDefault(emptyList())
                .also { cachedConfiguredStores = it }
        }
        val availableByPkg = availableExtensions.groupBy { it.pkgName }
        val installedExtensionsMap = installedExtensionMapFlow.value.toMutableMap()
        var changed = false
        for ((pkgName, extension) in installedExtensionsMap) {
            val candidates = availableByPkg[pkgName].orEmpty()
            val updated = reconcileInstalledExtension(
                extension = extension,
                candidatesForPkg = candidates,
                configuredStores = configuredStores,
                recordedOrigin = ExtensionOriginStore.getRecordedOrigin(context, pkgName),
                hasLoadedCatalog = true,
            )
            if (updated != extension) {
                installedExtensionsMap[pkgName] = updated
                changed = true
            }
        }
        if (changed) {
            installedExtensionMapFlow.value = installedExtensionsMap
        }
        updatePendingUpdatesCount()
    }

    /**
     * Returns a flow of the installation process for the given extension. It will complete
     * once the extension is installed or throws an error. The process will be canceled if
     * unsubscribed before its completion.
     *
     * @param extension The extension to be installed.
     */
    fun installExtension(extension: Extension.Available): Flow<InstallStep> {
        ExtensionOriginStore.recordInstall(
            context = context,
            pkgName = extension.pkgName,
            store = extension.store,
            signatureHash = extension.store.signingKey,
            versionCode = extension.versionCode,
        )
        return installer.downloadAndInstall(extension.apkUrl, extension)
    }

    /**
     * Returns a flow of the installation process for the given extension. It will complete
     * once the extension is updated or throws an error. The process will be canceled if
     * unsubscribed before its completion.
     *
     * @param extension The extension to be updated.
     */
    fun updateExtension(extension: Extension.Installed): Flow<InstallStep> {
        val canonicalPkg = ExtensionInstaller.canonicalPackageKey(extension.pkgName)
        val targetStoreUrl = extension.updateStoreIndexUrl ?: extension.resolvedStoreIndexUrl
        val map = availableExtensionMapFlow.value
        val availableExt = targetStoreUrl?.let { map[availableExtensionKey(canonicalPkg, it)] }
            ?: run {
                val isAnimeExt = extension.isAnime ||
                    canonicalPkg.contains("animeextension") ||
                    canonicalPkg.startsWith("eu.kanade.tachiyomi.animeextension")
                val pkgCandidates = map.values.filter { it.pkgName == canonicalPkg }
                selectUpdateCandidateForInstalled(extension, pkgCandidates, isAnimeExt)
                    ?.takeIf { hasExtensionUpdate(extension, it, isAnimeExt) }
            }
            ?: return emptyFlow()
        ExtensionOriginStore.recordInstall(
            context = context,
            pkgName = canonicalPkg,
            store = availableExt.store,
            signatureHash = availableExt.store.signingKey,
            versionCode = availableExt.versionCode,
        )
        val isUpdateForPrivatelyInstalled = !extension.isShared
        return installer.downloadAndInstall(availableExt.apkUrl, availableExt, isUpdateForPrivatelyInstalled)
    }

    fun cancelInstallUpdateExtension(extension: Extension) {
        installer.cancelInstall(extension.pkgName)
    }

    /**
     * Sets to "installing" status of an extension installation.
     *
     * @param downloadId The id of the download.
     */
    fun setInstalling(downloadId: Long) {
        installer.updateInstallStep(downloadId, InstallStep.Installing)
    }

    fun updateInstallStep(downloadId: Long, step: InstallStep) {
        installer.updateInstallStep(downloadId, step)
    }

    /**
     * Uninstalls the extension that matches the given package name.
     *
     * @param extension The extension to uninstall.
     */
    fun uninstallExtension(extension: Extension) {
        val isPrivate = (extension as? Extension.Installed)?.isShared == false
        installer.uninstallApk(extension.pkgName, isPrivate = isPrivate)
    }

    /**
     * Adds the given extension to the list of trusted extensions. It also loads in background the
     * now trusted extensions.
     *
     * @param extension the extension to trust
     */
    suspend fun trust(extension: Extension.Untrusted) {
        untrustedExtensionMapFlow.value[extension.pkgName] ?: return

        trustExtension.trust(extension.pkgName, extension.versionCode, extension.signatureHash)

        untrustedExtensionMapFlow.value -= extension.pkgName

        ExtensionLoader.loadExtensionFromPkgName(context, extension.pkgName)
            .let { it as? LoadResult.Success }
            ?.let { registerNewExtension(it.extension) }
    }

    /**
     * Re-evaluates currently untrusted extensions (e.g. after adding, refreshing, or restoring a repository)
     * so extensions whose signing certificate now matches a configured repository are promoted automatically.
     */
    suspend fun reloadUntrustedExtensions() {
        val currentUntrusted = untrustedExtensionMapFlow.value.values.toList()
        if (currentUntrusted.isEmpty()) return

        val remainingUntrusted = untrustedExtensionMapFlow.value.toMutableMap()
        var promotedAny = false
        for (extension in currentUntrusted) {
            when (val result = ExtensionLoader.loadExtensionFromPkgName(context, extension.pkgName)) {
                is LoadResult.Success -> {
                    remainingUntrusted.remove(extension.pkgName)
                    registerNewExtension(result.extension.withUpdateCheck())
                    promotedAny = true
                }
                is LoadResult.Untrusted -> {
                    remainingUntrusted[extension.pkgName] = result.extension
                }
                is LoadResult.Error -> Unit
            }
        }
        untrustedExtensionMapFlow.value = remainingUntrusted
        if (promotedAny) {
            updatePendingUpdatesCount()
        }
    }

    /**
     * Registers the given extension in this and the source managers.
     *
     * @param extension The extension to be registered.
     */
    private fun invalidateExtensionCaches(
        pkgName: String,
        sources: List<eu.kanade.tachiyomi.source.Source> = emptyList(),
    ) {
        iconMap.remove(pkgName)
        sources.forEach { src ->
            runCatching {
                sourceIdToPkgCache[src.id] = pkgName
                sourceIconBitmapCache.remove(src.id)
            }
        }
    }

    private fun registerNewExtension(extension: Extension.Installed) {
        invalidateExtensionCaches(extension.pkgName, extension.sources)
        installedExtensionMapFlow.update { it + extension }
    }

    /**
     * Registers the given updated extension in this and the source managers previously removing
     * the outdated ones.
     *
     * @param extension The extension to be registered.
     */
    private fun registerUpdatedExtension(extension: Extension.Installed) {
        invalidateExtensionCaches(extension.pkgName, extension.sources)
        installedExtensionMapFlow.update { it + extension }
    }

    /**
     * Unregisters the extension in this and the source managers given its package name. Note this
     * method is called for every uninstalled application in the system.
     *
     * @param pkgName The package name of the uninstalled application.
     */
    private fun unregisterExtension(pkgName: String) {
        iconMap.remove(pkgName)
        ExtensionOriginStore.clearOrigin(context, pkgName)
        installedExtensionMapFlow.value[pkgName]?.sources?.forEach { src ->
            runCatching {
                sourceIdToPkgCache.remove(src.id, pkgName)
                sourceIconBitmapCache.remove(src.id)
            }
        }
        installedExtensionMapFlow.update { it - pkgName }
        untrustedExtensionMapFlow.update { it - pkgName }
    }

    private suspend fun handlePrivateExtensionInstalled(pkgName: String): Boolean {
        return when (val result = ExtensionLoader.loadExtensionFromPkgName(context, pkgName)) {
            is LoadResult.Success -> {
                invalidateExtensionCaches(result.extension.pkgName, result.extension.sources)
                installedExtensionMapFlow.update { it + result.extension.withUpdateCheck() }
                untrustedExtensionMapFlow.update { it - pkgName }
                updatePendingUpdatesCount()
                true
            }
            is LoadResult.Untrusted -> {
                installedExtensionMapFlow.update { it - result.extension.pkgName }
                untrustedExtensionMapFlow.update { it + result.extension }
                updatePendingUpdatesCount()
                true
            }
            LoadResult.Error -> {
                ExtensionLoader.uninstallPrivateExtension(context, pkgName)
                false
            }
        }
    }

    /**
     * Listener which receives events of the extensions being installed, updated or removed.
     */
    private inner class InstallationListener : ExtensionInstallReceiver.Listener {

        override fun onExtensionInstalled(extension: Extension.Installed) {
            registerNewExtension(extension.withUpdateCheck())
            updatePendingUpdatesCount()
        }

        override fun onExtensionUpdated(extension: Extension.Installed) {
            registerUpdatedExtension(extension.withUpdateCheck())
            updatePendingUpdatesCount()
        }

        override fun onExtensionUntrusted(extension: Extension.Untrusted) {
            installedExtensionMapFlow.update { it - extension.pkgName }
            untrustedExtensionMapFlow.update { it + extension }
            updatePendingUpdatesCount()
        }

        override fun onPackageUninstalled(pkgName: String, isSystemPackage: Boolean) {
            if (isSystemPackage && installedExtensionMapFlow.value[pkgName]?.isShared == false) {
                return
            }
            if (!isSystemPackage) {
                ExtensionLoader.uninstallPrivateExtension(context, pkgName)
            }
            unregisterExtension(pkgName)
            updatePendingUpdatesCount()
        }
    }

    /**
     * Extension method to set the update field of an installed extension.
     */
    private fun Extension.Installed.withUpdateCheck(): Extension.Installed {
        val configuredStores = cachedConfiguredStores
        val candidates = availableExtensionMapFlow.value.values.filter { it.pkgName == pkgName }
        return reconcileInstalledExtension(
            extension = this,
            candidatesForPkg = candidates,
            configuredStores = configuredStores,
            recordedOrigin = ExtensionOriginStore.getRecordedOrigin(context, pkgName),
            hasLoadedCatalog = availableExtensionMapFlow.value.isNotEmpty(),
        )
    }

    private fun Extension.Installed.updateExists(availableExtension: Extension.Available? = null): Boolean {
        val isAnimeExt =
            isAnime || pkgName.contains("animeextension") || pkgName.startsWith("eu.kanade.tachiyomi.animeextension")
        val availableExt = availableExtension
            ?: selectUpdateCandidateForInstalled(
                installed = this,
                candidates = availableExtensionMapFlow.value.values.filter { it.pkgName == pkgName },
                isAnime = isAnimeExt,
            )
            ?: return false
        return hasExtensionUpdate(this, availableExt, isAnimeExt)
    }

    fun clearTransientCaches() {
        iconMap.clear()
        sourceIconBitmapCache.evictAll()
    }

    private fun updatePendingUpdatesCount() {
        val pendingUpdateCount = installedExtensionMapFlow.value.values.count {
            it.hasUpdate
        }
        preferences.extensionUpdatesCount.set(pendingUpdateCount)
        if (pendingUpdateCount == 0) {
            ExtensionUpdateNotifier(context).dismiss()
        }
    }

    private operator fun <T : Extension> Map<String, T>.plus(extension: T) = plus(extension.pkgName to extension)

    private fun <T : Extension> StateFlow<Map<String, T>>.mapExtensions(scope: CoroutineScope): StateFlow<List<T>> {
        return map { it.values.toList() }.stateIn(scope, SharingStarted.Lazily, value.values.toList())
    }
}

internal fun availableExtensionKey(pkgName: String, storeIndexUrl: String): String {
    return "${ExtensionInstaller.canonicalPackageKey(pkgName)}::$storeIndexUrl"
}

internal fun deduplicateAvailableExtensions(extensions: List<Extension.Available>): List<Extension.Available> {
    return extensions
        .groupBy { it.pkgName }
        .values
        .map { candidates ->
            candidates.maxWith(
                compareBy<Extension.Available> { it.libVersion }
                    .thenBy { normalizeAnimeVersionCode(it.versionCode, it.libVersion) }
                    .thenBy { it.versionCode },
            )
        }
}

internal fun deduplicateAvailableExtensionsByStore(extensions: List<Extension.Available>): List<Extension.Available> {
    return extensions
        .groupBy { it.pkgName to it.store.indexUrl }
        .values
        .map { candidates ->
            candidates.maxWith(
                compareBy<Extension.Available> { it.libVersion }
                    .thenBy { normalizeAnimeVersionCode(it.versionCode, it.libVersion) }
                    .thenBy { it.versionCode },
            )
        }
}

internal fun selectUpdateCandidateForInstalled(
    installed: Extension.Installed,
    candidates: List<Extension.Available>,
    isAnime: Boolean,
): Extension.Available? {
    if (candidates.isEmpty()) return null
    val originUrl = installed.resolvedStoreIndexUrl
    val sameStore = originUrl?.let { url -> candidates.firstOrNull { it.store.indexUrl == url } }
    if (sameStore != null && hasExtensionUpdate(installed, sameStore, isAnime)) {
        return sameStore
    }

    val installedSig = installed.signatureHash.trim().lowercase()
    if (installedSig.isNotEmpty()) {
        val compatibleNewer = candidates
            .filter {
                it.store.signingKey.trim().lowercase() == installedSig &&
                    hasExtensionUpdate(installed, it, isAnime)
            }
            .maxWithOrNull(
                compareBy<Extension.Available> { it.libVersion }
                    .thenBy { normalizeAnimeVersionCode(it.versionCode, it.libVersion) }
                    .thenBy { it.versionCode },
            )
        if (compatibleNewer != null) {
            return compatibleNewer
        }
        if (sameStore != null) {
            return sameStore
        }
        return candidates.firstOrNull { it.store.signingKey.trim().lowercase() == installedSig }
    }

    if (sameStore != null) {
        return sameStore
    }
    return candidates.takeIf { it.size == 1 && originUrl == null }?.firstOrNull()
}

internal fun reconcileInstalledExtension(
    extension: Extension.Installed,
    candidatesForPkg: List<Extension.Available>,
    configuredStores: List<ExtensionStore>,
    recordedOrigin: ExtensionOriginStore.RecordedOrigin? = null,
    hasLoadedCatalog: Boolean = true,
): Extension.Installed {
    val resolvedOrigin = ExtensionOriginStore.resolveInstalledExtensionOrigin(
        pkgName = extension.pkgName,
        signatureHashes = listOfNotNull(extension.signatureHash.takeIf { it.isNotBlank() }),
        recordedOrigin = recordedOrigin,
        configuredStores = configuredStores,
        availableCandidatesForPkg = candidatesForPkg,
    )

    val effectiveStore = extension.store ?: resolvedOrigin?.store
    val effectiveStoreName = extension.storeName?.takeIf { it.isNotBlank() }
        ?: resolvedOrigin?.storeName
        ?: effectiveStore?.displayRepoName()
    val effectiveStoreIndexUrl = extension.storeIndexUrl?.takeIf { it.isNotBlank() }
        ?: resolvedOrigin?.storeIndexUrl
        ?: effectiveStore?.indexUrl

    val withOrigin = extension.copy(
        store = effectiveStore,
        storeName = effectiveStoreName,
        storeIndexUrl = effectiveStoreIndexUrl,
    )

    if (candidatesForPkg.isEmpty()) {
        return withOrigin.copy(
            isObsolete = if (hasLoadedCatalog) true else withOrigin.isObsolete,
            hasUpdate = false,
            updateStoreName = null,
            updateStoreIndexUrl = null,
        )
    }

    val isAnimeExt = withOrigin.isAnime ||
        withOrigin.pkgName.contains("animeextension") ||
        withOrigin.pkgName.startsWith("eu.kanade.tachiyomi.animeextension")
    val updateCandidate = selectUpdateCandidateForInstalled(withOrigin, candidatesForPkg, isAnimeExt)
    val hasUpdate = updateCandidate != null && hasExtensionUpdate(withOrigin, updateCandidate, isAnimeExt)
    val isCrossRepoUpdate = hasUpdate &&
        updateCandidate != null &&
        effectiveStoreIndexUrl != null &&
        updateCandidate.store.indexUrl != effectiveStoreIndexUrl

    return withOrigin.copy(
        isObsolete = false,
        hasUpdate = hasUpdate,
        updateStoreName = if (isCrossRepoUpdate) updateCandidate!!.store.displayRepoName() else null,
        updateStoreIndexUrl = if (isCrossRepoUpdate) updateCandidate!!.store.indexUrl else null,
    )
}

internal fun normalizeAnimeVersionCode(code: Long, libVersion: Double): Long {
    if (libVersion >= 1.0 && libVersion % 1.0 == 0.0) {
        val prefix = libVersion.toLong() * 100_000L
        if (code in prefix until (prefix + 100_000L)) {
            return code - prefix
        }
    }
    return code
}

internal fun hasExtensionUpdate(
    installed: Extension.Installed,
    available: Extension.Available,
    isAnime: Boolean,
): Boolean {
    return if (isAnime) {
        val installedNormalized = normalizeAnimeVersionCode(installed.versionCode, installed.libVersion)
        val availableNormalized = normalizeAnimeVersionCode(available.versionCode, available.libVersion)
        if (available.versionName == installed.versionName && availableNormalized == installedNormalized) {
            return false
        }
        available.libVersion > installed.libVersion ||
            (available.libVersion == installed.libVersion && availableNormalized > installedNormalized)
    } else {
        available.versionCode > installed.versionCode || available.libVersion > installed.libVersion
    }
}
