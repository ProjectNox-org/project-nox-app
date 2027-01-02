package eu.kanade.tachiyomi.extension.util

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import eu.kanade.domain.extension.interactor.TrustExtension
import eu.kanade.domain.source.service.SourcePreferences
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.LoadResult
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.SourceFactory
import eu.kanade.tachiyomi.util.lang.Hash
import eu.kanade.tachiyomi.util.storage.copyAndSetReadOnlyTo
import eu.kanade.tachiyomi.util.system.ChildFirstPathClassLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.domain.extension.model.ExtensionStore
import mihon.domain.extension.repository.ExtensionStoreRepository
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.injectLazy
import java.io.File

/**
 * Class that handles the loading of the extensions. Supports two kinds of extensions:
 *
 * 1. Shared extension: This extension is installed to the system with package
 * installer, so other variants of Tachiyomi and its forks can also use this extension.
 *
 * 2. Private extension: This extension is put inside private data directory of the
 * running app, so this extension can only be used by the running app and not shared
 * with other apps.
 *
 * When both kinds of extensions are installed with a same package name, shared
 * extension will be used unless the version codes are different. In that case the
 * one with higher version code will be used.
 */
internal object ExtensionLoader {

    private val preferences: SourcePreferences by injectLazy()
    private val trustExtension: TrustExtension by injectLazy()
    private val storeRepository: ExtensionStoreRepository by injectLazy()
    private val app: android.app.Application by injectLazy()
    private val loadNsfwSource: Boolean
        get() = preferences.contentRatingValue().allowsNsfw

    private val extensionLoadDispatcher by lazy {
        val parallelism = if (eu.kanade.domain.ui.model.DevicePerformanceTier.isEntryLevelDevice(app)) 2 else 4
        Dispatchers.IO.limitedParallelism(parallelism)
    }

    private data class CachedArchiveKey(val path: String, val length: Long, val lastModified: Long)
    private val privateArchiveInfoCache = java.util.concurrent.ConcurrentHashMap<CachedArchiveKey, PackageInfo>()

    private const val EXTENSION_FEATURE = "tachiyomi.extension"
    private const val ANIME_EXTENSION_FEATURE = "tachiyomi.animeextension"
    private const val METADATA_SOURCE_CLASS = "tachiyomi.extension.class"
    private const val METADATA_SOURCE_FACTORY = "tachiyomi.extension.factory"
    private const val METADATA_NSFW = "tachiyomi.extension.nsfw"

    private const val METADATA_NAME = "tachiyomix.name"
    private const val METADATA_ANIME_NAME = "aniyomix.name"
    private const val METADATA_EXTENSION_LIB = "tachiyomix.extensionLib"
    private const val METADATA_CONTENT_WARNING = "tachiyomix.contentWarning"
    private const val METADATA_ANIME_CONTENT_WARNING = "aniyomix.contentWarning"
    private const val CONTENT_WARNING_MIXED = 2

    private val lastLoadErrors = java.util.concurrent.ConcurrentHashMap<String, String>()

    fun getLastLoadError(pkgName: String): String? = lastLoadErrors[pkgName]

    fun snapshotLoadErrors(): Map<String, String> = HashMap(lastLoadErrors)

    private fun recordLoadError(pkgName: String, reason: String) {
        lastLoadErrors[pkgName] = reason
        logcat(LogPriority.ERROR) { "[NoxSourceAudit] Extension load error [$pkgName]: $reason" }
    }

    private val SUPPORTED_LIB_VERSIONS = listOf(1.4, 1.6)

    @Suppress("DEPRECATION")
    private val PACKAGE_FLAGS = PackageManager.GET_CONFIGURATIONS or
        PackageManager.GET_META_DATA or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    private const val PRIVATE_EXTENSION_EXTENSION = "ext"

    private fun getPrivateExtensionDir(context: Context) = File(context.filesDir, "exts")

    @Suppress("DEPRECATION")
    private val METADATA_AND_SIGNATURE_FLAGS = PackageManager.GET_META_DATA or
        PackageManager.GET_SIGNATURES or
        (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) PackageManager.GET_SIGNING_CERTIFICATES else 0)

    private fun getPackageArchiveInfoCompat(pkgManager: PackageManager, path: String): PackageInfo? {
        val pkg = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pkgManager.getPackageArchiveInfo(
                    path,
                    PackageManager.PackageInfoFlags.of(PACKAGE_FLAGS.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pkgManager.getPackageArchiveInfo(path, PACKAGE_FLAGS)
            } ?: if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pkgManager.getPackageArchiveInfo(
                    path,
                    PackageManager.PackageInfoFlags.of(METADATA_AND_SIGNATURE_FLAGS.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                pkgManager.getPackageArchiveInfo(path, METADATA_AND_SIGNATURE_FLAGS)
            }
        } catch (e: Throwable) {
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pkgManager.getPackageArchiveInfo(
                        path,
                        PackageManager.PackageInfoFlags.of(METADATA_AND_SIGNATURE_FLAGS.toLong()),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pkgManager.getPackageArchiveInfo(path, METADATA_AND_SIGNATURE_FLAGS)
                }
            } catch (e2: Throwable) {
                logcat(LogPriority.ERROR, e2) { "Failed to get package archive info for $path" }
                null
            }
        }
        pkg?.applicationInfo?.fixBasePaths(path)
        return pkg
    }

    fun installPrivateExtensionFile(context: Context, file: File): Boolean {
        return installPrivateExtensionPackage(context, file) != null
    }

    fun installPrivateExtensionPackage(
        context: Context,
        file: File,
        notifyBroadcast: Boolean = true,
    ): String? {
        val extension = getPackageArchiveInfoCompat(context.packageManager, file.absolutePath)
            ?.takeIf { isPackageAnExtension(it) } ?: return null
        val pkgName = extension.packageName ?: return null
        val currentExtension = getExtensionPackageInfoFromPkgName(context, pkgName)

        if (currentExtension != null) {
            if (PackageInfoCompat.getLongVersionCode(extension) <
                PackageInfoCompat.getLongVersionCode(currentExtension)
            ) {
                logcat(LogPriority.ERROR) { "Installed extension version is higher. Downgrading is not allowed." }
                return null
            }

            val extensionSignatures = getSignatures(extension)
            val currentSignatures = getSignatures(currentExtension)
            // A signed extension can only be replaced by the same signer set. Accepting an unsigned
            // package here let anyone swap a trusted extension for modified code.
            if (!currentSignatures.isNullOrEmpty()) {
                if (extensionSignatures.isNullOrEmpty() ||
                    extensionSignatures.toSet() != currentSignatures.toSet()
                ) {
                    logcat(LogPriority.ERROR) { "Installed extension signature is not matched." }
                    return null
                }
            }
        }

        val privateDir = getPrivateExtensionDir(context).apply { mkdirs() }
        val target = File(privateDir, "$pkgName.$PRIVATE_EXTENSION_EXTENSION")
        return try {
            installStagedFromFile(file, target, readOnly = true)
            if (notifyBroadcast) {
                if (currentExtension != null) {
                    ExtensionInstallReceiver.notifyReplaced(context, pkgName)
                } else {
                    ExtensionInstallReceiver.notifyAdded(context, pkgName)
                }
            }
            pkgName
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to copy extension file." }
            null
        }
    }

    private fun installStagedFromFile(source: File, target: File, readOnly: Boolean) {
        require(source.isFile && source.length() > 0L) { "Empty extension file" }
        if (target.isDirectory) throw java.io.IOException("Target is a directory: ${target.name}")
        target.parentFile?.mkdirs()
        val temp = File.createTempFile("ext-stage-", ".tmp", target.parentFile)
        val backup = File(target.parentFile, "${target.name}.bak")
        try {
            source.inputStream().use { input ->
                java.io.FileOutputStream(temp).use { out ->
                    val buf = ByteArray(64 * 1024)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n < 0) break
                        out.write(buf, 0, n)
                        total += n
                    }
                    out.fd.sync()
                    check(total == source.length()) { "Incomplete staged copy for ${target.name}" }
                }
            }
            if (readOnly) check(temp.setReadOnly()) { "Unable to mark extension file read-only" }
            val hadExisting = target.exists()
            if (hadExisting) {
                backup.delete()
                check(target.renameTo(backup)) { "Unable to back up existing extension ${target.name}" }
            }
            try {
                val moved = runCatching {
                    java.nio.file.Files.move(
                        temp.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE,
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                    true
                }.getOrElse {
                    java.nio.file.Files.move(
                        temp.toPath(),
                        target.toPath(),
                        java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    )
                    true
                }
                check(moved && target.exists())
                if (hadExisting) backup.delete()
            } catch (e: Throwable) {
                if (hadExisting && backup.exists() && !target.exists()) {
                    backup.renameTo(target)
                }
                throw e
            }
        } finally {
            temp.delete()
        }
    }

    fun uninstallPrivateExtension(context: Context, pkgName: String) {
        File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXTENSION_EXTENSION").delete()
    }

    enum class InstallConflictReason {
        DEBUG_BUILD_INSTALLED,
        SIGNATURE_MISMATCH,
    }

    fun checkInstallConflict(
        context: Context,
        pkgName: String,
        expectedSigningKey: String,
    ): InstallConflictReason? {
        val current = getExtensionPackageInfoFromPkgName(context, pkgName) ?: return null
        val appInfo = current.applicationInfo
        val isDebuggable = appInfo != null && (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
        if (isDebuggable) {
            return InstallConflictReason.DEBUG_BUILD_INSTALLED
        }
        val expected = expectedSigningKey.trim().lowercase()
        if (expected.isNotEmpty()) {
            val currentSigs = getSignatures(current).orEmpty().map { it.trim().lowercase() }.filter { it.isNotEmpty() }
            if (currentSigs.isEmpty() || expected !in currentSigs) {
                return InstallConflictReason.SIGNATURE_MISMATCH
            }
        }
        return null
    }

    /**
     * Return a list of all the available extensions initialized concurrently.
     *
     * @param context The application context.
     */
    suspend fun loadExtensions(context: Context): List<LoadResult> {
        val pkgManager = context.packageManager

        val installedPkgs = try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                pkgManager.getInstalledPackages(PackageManager.PackageInfoFlags.of(PACKAGE_FLAGS.toLong()))
            } else {
                @Suppress("DEPRECATION")
                pkgManager.getInstalledPackages(PACKAGE_FLAGS)
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) {
                "Failed to get installed packages with PACKAGE_FLAGS, falling back to GET_META_DATA"
            }
            try {
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    pkgManager.getInstalledPackages(
                        PackageManager.PackageInfoFlags.of(PackageManager.GET_META_DATA.toLong()),
                    )
                } else {
                    @Suppress("DEPRECATION")
                    pkgManager.getInstalledPackages(PackageManager.GET_META_DATA)
                }
            } catch (e2: Throwable) {
                logcat(LogPriority.ERROR, e2) { "Failed to get installed packages" }
                emptyList()
            }
        }

        val sharedExtPkgs = installedPkgs
            .filter { isPackageAnExtension(it) }
            .map { ExtensionInfo(packageInfo = it, isShared = true) }

        val privateExtFiles = try {
            getPrivateExtensionDir(context)
                .listFiles()
                ?.filter { it.isFile && it.extension == PRIVATE_EXTENSION_EXTENSION }
                .orEmpty()
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to list private extension packages" }
            emptyList()
        }

        val privateExtPkgs = if (privateExtFiles.isEmpty()) {
            emptyList()
        } else {
            withContext(extensionLoadDispatcher) {
                coroutineScope {
                    privateExtFiles.map { file ->
                        async {
                            runCatching {
                                // Just in case, since Android 14+ requires them to be read-only
                                if (file.canWrite()) {
                                    file.setReadOnly()
                                }
                                val key = CachedArchiveKey(file.absolutePath, file.length(), file.lastModified())
                                val pkgInfo = privateArchiveInfoCache[key]
                                    ?: getPackageArchiveInfoCompat(pkgManager, file.absolutePath)?.also {
                                        privateArchiveInfoCache[key] = it
                                    }
                                pkgInfo?.takeIf { isPackageAnExtension(it) }
                                    ?.let { ExtensionInfo(packageInfo = it, isShared = false) }
                            }.getOrNull()
                        }
                    }.awaitAll().filterNotNull()
                }
            }
        }

        val extPkgs = extensionCandidates(sharedExtPkgs.asSequence(), privateExtPkgs.asSequence()) { it.packageInfo.packageName }
            .mapNotNull { (candidate, local) -> selectExtensionPackage(candidate, local) }

        if (extPkgs.isEmpty()) return emptyList()

        // Load each extension concurrently on a bounded IO dispatcher without blocking the caller thread.
        return withContext(extensionLoadDispatcher) {
            coroutineScope {
                val configuredStores = runCatching { storeRepository.getAll() }.getOrDefault(emptyList())
                val deferred = extPkgs.map { extensionInfo ->
                    async {
                        try {
                            loadExtension(context, extensionInfo, configuredStores)
                        } catch (e: Throwable) {
                            logcat(LogPriority.ERROR, e) {
                                "Failed to load extension ${extensionInfo.packageInfo.packageName}"
                            }
                            LoadResult.Error
                        }
                    }
                }
                deferred.awaitAll()
            }
        }
    }

    // Adapted from Yomotsu v0.24.0 (14002549df, Apache-2.0): consume private APK metadata once, avoid re-reading APKs.
    internal fun <T : Any> extensionCandidates(
        shared: Sequence<T>,
        local: Sequence<T>,
        name: (T) -> String?,
    ): List<Pair<T, T?>> {
        val privateByName = local.groupBy(name)
        return (shared + privateByName.values.asSequence().map { it.first() })
            .distinctBy(name)
            .map { it to privateByName[name(it)]?.singleOrNull() }
            .toList()
    }

    /**
     * Attempts to load an extension from the given package name. It checks if the extension
     * contains the required feature flag before trying to load it.
     */
    suspend fun loadExtensionFromPkgName(context: Context, pkgName: String): LoadResult {
        val extensionPackage = getExtensionInfoFromPkgName(context, pkgName)
        if (extensionPackage == null) {
            logcat(LogPriority.ERROR) { "Extension package is not found ($pkgName)" }
            return LoadResult.Error
        }
        val configuredStores = runCatching { storeRepository.getAll() }.getOrDefault(emptyList())
        return loadExtension(context, extensionPackage, configuredStores)
    }

    fun getExtensionPackageInfoFromPkgName(context: Context, pkgName: String): PackageInfo? {
        return getExtensionInfoFromPkgName(context, pkgName)?.packageInfo
    }

    private fun getExtensionInfoFromPkgName(context: Context, pkgName: String): ExtensionInfo? {
        val privateExtensionFile = File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXTENSION_EXTENSION")
        val privatePkg = if (privateExtensionFile.isFile) {
            if (privateExtensionFile.canWrite()) {
                privateExtensionFile.setReadOnly()
            }
            getPackageArchiveInfoCompat(context.packageManager, privateExtensionFile.absolutePath)
                ?.takeIf { isPackageAnExtension(it) }
                ?.let {
                    ExtensionInfo(
                        packageInfo = it,
                        isShared = false,
                    )
                }
        } else {
            null
        }

        val sharedPkg = try {
            val pkg = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                context.packageManager.getPackageInfo(
                    pkgName,
                    PackageManager.PackageInfoFlags.of(PACKAGE_FLAGS.toLong()),
                )
            } else {
                @Suppress("DEPRECATION")
                context.packageManager.getPackageInfo(pkgName, PACKAGE_FLAGS)
            }
            pkg.takeIf { isPackageAnExtension(it) }
                ?.let {
                    ExtensionInfo(
                        packageInfo = it,
                        isShared = true,
                    )
                }
        } catch (_: PackageManager.NameNotFoundException) {
            null
        }

        return selectExtensionPackage(sharedPkg, privatePkg)
    }

    /**
     * Loads an extension
     *
     * @param context The application context.
     * @param extensionInfo The extension to load.
     */
    private suspend fun loadExtension(
        context: Context,
        extensionInfo: ExtensionInfo,
        configuredStores: List<ExtensionStore> = emptyList(),
    ): LoadResult {
        return try {
            val pkgManager = context.packageManager
            val pkgInfo = extensionInfo.packageInfo
            val appInfo = pkgInfo.applicationInfo ?: return LoadResult.Error
            val pkgName = pkgInfo.packageName ?: return LoadResult.Error
            val isAnime = extensionInfo.isAnime

            val apkPath = appInfo.sourceDir ?: (
                if (!extensionInfo.isShared) {
                    File(getPrivateExtensionDir(context), "$pkgName.$PRIVATE_EXTENSION_EXTENSION").takeIf {
                        it.exists()
                    }?.absolutePath
                } else {
                    null
                }
                ) ?: return LoadResult.Error
            appInfo.sourceDir = apkPath
            appInfo.publicSourceDir = apkPath

            val extName = try {
                (if (isAnime) appInfo.metaData?.getString(METADATA_ANIME_NAME) else null)
                    ?.takeIf { it.isNotBlank() }
                    ?: appInfo.metaData?.getString(METADATA_NAME)?.takeIf { it.isNotBlank() }
                    ?: pkgManager.getApplicationLabel(appInfo).toString()
                        .substringAfter("Aniyomi: ")
                        .substringAfter("Tachiyomi: ")
            } catch (e: Throwable) {
                pkgName.substringAfterLast('.')
            }
            val versionName = pkgInfo.versionName
            val versionCode = PackageInfoCompat.getLongVersionCode(pkgInfo)

            if (versionName.isNullOrEmpty()) {
                logcat(LogPriority.WARN) { "Missing versionName for extension $extName" }
                return LoadResult.Error
            }

            // Validate lib version
            val libVersion = appInfo.metaData?.getFloat(METADATA_EXTENSION_LIB)
                ?.takeUnless { it == 0.0f }
                ?.toString()
                ?.toDoubleOrNull()
                ?: appInfo.metaData?.getInt("aniyomi.animeextension.libVersion")?.toDouble()
                ?: appInfo.metaData?.getInt("tachiyomi.animeextension.libVersion")?.toDouble()
                ?: versionName.substringBeforeLast('.').toDoubleOrNull()
            val isLibSupported = if (isAnime) {
                true
            } else {
                libVersion != null && libVersion in SUPPORTED_LIB_VERSIONS
            }
            if (!isLibSupported) {
                logcat(LogPriority.WARN) {
                    "Lib version is $libVersion, while only version(s) ${SUPPORTED_LIB_VERSIONS.joinToString()} are supported"
                }
                return LoadResult.Error
            }

            val signatures = getSignatures(pkgInfo)
            val isDebuggable = (appInfo.flags and ApplicationInfo.FLAG_DEBUGGABLE) != 0
            val origin = ExtensionOriginStore.resolveInstalledExtensionOrigin(
                pkgName = pkgName,
                signatureHashes = signatures.orEmpty(),
                recordedOrigin = ExtensionOriginStore.getRecordedOrigin(context, pkgName),
                configuredStores = configuredStores,
                isDebuggable = isDebuggable,
            )
            val isInternalPrivateExt = runCatching {
                val srcPath = appInfo.sourceDir?.let { File(it).canonicalPath }.orEmpty()
                val privPath = getPrivateExtensionDir(context).canonicalPath + File.separator
                srcPath.startsWith(privPath)
            }.getOrDefault(false)
            if (signatures.isNullOrEmpty()) {
                if (!isInternalPrivateExt) {
                    logcat(LogPriority.WARN) { "Package $pkgName isn't signed" }
                    return LoadResult.Error
                }
            } else if (!isInternalPrivateExt && !trustExtension.isTrusted(pkgInfo, signatures)) {
                val extension = Extension.Untrusted(
                    extName,
                    pkgName,
                    versionName,
                    versionCode,
                    libVersion ?: 0.0,
                    signatures.lastOrNull() ?: "",
                    isAnime = isAnime,
                    storeName = origin?.storeName,
                    storeIndexUrl = origin?.storeIndexUrl,
                    isDebuggable = isDebuggable,
                )
                logcat(LogPriority.WARN) { "Extension $pkgName isn't trusted" }
                return LoadResult.Untrusted(extension)
            }

            val nsfwKey = if (isAnime) "tachiyomi.animeextension.nsfw" else METADATA_NSFW
            val tachiyomixWarning = appInfo.metaData?.getInt(METADATA_CONTENT_WARNING) ?: 0
            val aniyomixWarning = if (isAnime) appInfo.metaData?.getInt(METADATA_ANIME_CONTENT_WARNING) ?: 0 else 0
            val isNsfw = isContentWarningNsfw(
                contentWarning = maxOf(tachiyomixWarning, aniyomixWarning),
                legacyNsfw = appInfo.metaData?.getInt(nsfwKey) ?: 0,
            )
            // Keep NSFW extensions loaded in memory with isNsfw=true so ContentRating switches
            // take effect immediately without restart and handlePrivateExtensionInstalled never
            // deletes a legitimately installed adult extension. All UI lists and Global Search
            // filter dynamically against preferences.contentRating.

            val classLoader = try {
                ChildFirstPathClassLoader(appInfo.sourceDir, appInfo.nativeLibraryDir, context.classLoader)
            } catch (e: Throwable) {
                try {
                    dalvik.system.PathClassLoader(appInfo.sourceDir, appInfo.nativeLibraryDir, context.classLoader)
                } catch (e2: Throwable) {
                    logcat(LogPriority.ERROR, e2) { "Extension load error: $extName ($pkgName)" }
                    return LoadResult.Error
                }
            }

            val sourceClassKey = if (isAnime) "tachiyomi.animeextension.class" else METADATA_SOURCE_CLASS
            val sourceFactoryKey = if (isAnime) "tachiyomi.animeextension.factory" else METADATA_SOURCE_FACTORY
            val sourceClassString = appInfo.metaData?.getString(sourceClassKey)
                ?: (if (isAnime) appInfo.metaData?.getString("aniyomi.animeextension.class") else null)
                ?: appInfo.metaData?.getString(METADATA_SOURCE_CLASS)
                ?: appInfo.metaData?.getString(sourceFactoryKey)
                ?: (if (isAnime) appInfo.metaData?.getString("aniyomi.animeextension.factory") else null)
                ?: appInfo.metaData?.getString(METADATA_SOURCE_FACTORY)
            if (sourceClassString == null) {
                recordLoadError(pkgName, "Missing source class metadata (isAnime=$isAnime, isShared=${extensionInfo.isShared})")
                return LoadResult.Error
            }

            val sources = sourceClassString
                .split(";")
                .map {
                    val sourceClass = it.trim()
                    if (sourceClass.startsWith(".")) {
                        pkgInfo.packageName + sourceClass
                    } else {
                        sourceClass
                    }
                }
                .flatMap {
                    try {
                        when (val obj = Class.forName(it, false, classLoader).getDeclaredConstructor().newInstance()) {
                            is Source -> listOf(obj)
                            is SourceFactory -> obj.createSources()
                            is eu.kanade.tachiyomi.animesource.AnimeSourceFactory -> obj.createSources()
                            else -> throw Exception("Unknown source class type: ${obj.javaClass}")
                        }
                    } catch (e: Throwable) {
                        if (e is LinkageError || e is ClassNotFoundException || e.cause is LinkageError) {
                            recordLoadError(pkgName, "Linkage/class error ($it): ${e.message}")
                            return LoadResult.Error
                        }
                        try {
                            val fallBackClassLoader = dalvik.system.PathClassLoader(
                                appInfo.sourceDir,
                                null,
                                context.classLoader,
                            )
                            when (
                                val obj = Class.forName(
                                    it,
                                    false,
                                    fallBackClassLoader,
                                ).getDeclaredConstructor().newInstance()
                            ) {
                                is Source -> listOf(obj)
                                is SourceFactory -> obj.createSources()
                                is eu.kanade.tachiyomi.animesource.AnimeSourceFactory -> obj.createSources()
                                else -> throw Exception("Unknown source class type: ${obj.javaClass}")
                            }
                        } catch (e2: Throwable) {
                            recordLoadError(pkgName, "Fallback classload error ($it): ${e2.message}")
                            return LoadResult.Error
                        }
                    }
                }
                .map { loadedSource ->
                    if (isAnime) {
                        eu.kanade.tachiyomi.animesource.online.wrapAnimeSourceIfNeeded(loadedSource)
                    } else {
                        loadedSource
                    }
                }

            val langs = sources.map { it.lang }.toSet()
            val lang = when (langs.size) {
                0 -> ""
                1 -> langs.first()
                else -> "all"
            }

            // Icons are loaded lazily by BrowseIcons with LruCache; eager APK icon decoding stalls startup with 100+ extensions.
            val icon: android.graphics.drawable.Drawable? = null

            val extension = Extension.Installed(
                name = extName,
                pkgName = pkgName,
                versionName = versionName,
                versionCode = versionCode,
                libVersion = libVersion ?: 0.0,
                lang = lang,
                isNsfw = isNsfw,
                isAnime = isAnime,
                sources = sources,
                pkgFactory =
                appInfo.metaData?.getString(sourceFactoryKey)
                    ?: appInfo.metaData?.getString(METADATA_SOURCE_FACTORY),
                icon = icon,
                isShared = extensionInfo.isShared,
                store = origin?.store,
                signatureHash = signatures?.lastOrNull().orEmpty(),
                storeName = origin?.storeName,
                storeIndexUrl = origin?.storeIndexUrl,
                isDebuggable = isDebuggable,
            )
            lastLoadErrors.remove(pkgName)
            LoadResult.Success(extension)
        } catch (e: Throwable) {
            recordLoadError(extensionInfo.packageInfo.packageName ?: "unknown", "Exception: ${e.message}")
            LoadResult.Error
        }
    }

    /**
     * Choose which extension package to use based on version code
     *
     * @param shared extension installed to system
     * @param private extension installed to data directory
     */
    private fun selectExtensionPackage(shared: ExtensionInfo?, private: ExtensionInfo?): ExtensionInfo? {
        when {
            private == null && shared != null -> return shared
            shared == null && private != null -> return private
            shared == null && private == null -> return null
        }

        return if (PackageInfoCompat.getLongVersionCode(shared!!.packageInfo) >=
            PackageInfoCompat.getLongVersionCode(private!!.packageInfo)
        ) {
            shared
        } else {
            private
        }
    }

    internal fun isContentWarningNsfw(contentWarning: Int, legacyNsfw: Int): Boolean {
        return contentWarning >= CONTENT_WARNING_MIXED || legacyNsfw == 1
    }

    /**
     * Returns true if the given package is an extension.
     *
     * @param pkgInfo The package info of the application.
     */
    private fun isPackageAnExtension(pkgInfo: PackageInfo): Boolean {
        return pkgInfo.reqFeatures.orEmpty().any {
            it.name == EXTENSION_FEATURE || it.name == ANIME_EXTENSION_FEATURE
        } ||
            pkgInfo.packageName.contains("animeextension") ||
            pkgInfo.packageName.startsWith("eu.kanade.tachiyomi.animeextension") ||
            pkgInfo.packageName.startsWith("eu.kanade.tachiyomi.extension") ||
            hasAnimeMetadata(pkgInfo.applicationInfo)
    }

    private fun hasAnimeMetadata(appInfo: ApplicationInfo?): Boolean {
        val metaData = appInfo?.metaData ?: return false
        return metaData.containsKey("tachiyomi.animeextension.class") ||
            metaData.containsKey("tachiyomi.animeextension.factory") ||
            metaData.containsKey("aniyomi.animeextension.class") ||
            metaData.containsKey("aniyomi.animeextension.factory")
    }

    /**
     * Returns the signatures of the package or null if it's not signed.
     *
     * @param pkgInfo The package info of the application.
     * @return List SHA256 digest of the signatures
     */
    private fun getSignatures(pkgInfo: PackageInfo): List<String>? {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signingInfo = pkgInfo.signingInfo
            when {
                signingInfo != null && signingInfo.hasMultipleSigners() -> signingInfo.apkContentsSigners
                signingInfo != null -> signingInfo.signingCertificateHistory
                else ->
                    @Suppress("DEPRECATION")
                    pkgInfo.signatures
            }
        } else {
            @Suppress("DEPRECATION")
            pkgInfo.signatures
        }
        return signatures
            ?.map { Hash.sha256(it.toByteArray()) }
            ?.toList()
    }

    /**
     * On Android 13+ the ApplicationInfo generated by getPackageArchiveInfo doesn't
     * have sourceDir which breaks assets loading (used for getting icon here).
     */
    private fun ApplicationInfo.fixBasePaths(apkPath: String) {
        sourceDir = apkPath
        publicSourceDir = apkPath
    }

    private data class ExtensionInfo(
        val packageInfo: PackageInfo,
        val isShared: Boolean,
    ) {
        val isAnime: Boolean
            get() = packageInfo.reqFeatures.orEmpty().any { it.name == ANIME_EXTENSION_FEATURE } ||
                packageInfo.packageName.contains("animeextension") ||
                packageInfo.packageName.startsWith("eu.kanade.tachiyomi.animeextension") ||
                hasAnimeMetadata(packageInfo.applicationInfo)
    }
}
