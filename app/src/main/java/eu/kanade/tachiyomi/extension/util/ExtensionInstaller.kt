package eu.kanade.tachiyomi.extension.util

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.core.net.toUri
import eu.kanade.domain.base.BasePreferences
import eu.kanade.tachiyomi.extension.installer.Installer
import eu.kanade.tachiyomi.extension.model.Extension
import eu.kanade.tachiyomi.extension.model.InstallStep
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.storage.getUriCompat
import eu.kanade.tachiyomi.util.system.isPackageInstalled
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.ConcurrentHashMap

/**
 * The installer which installs, updates and uninstalls the extensions.
 *
 * @param context The application context.
 */
internal class ExtensionInstaller(
    private val context: Context,
    private val onPrivateExtensionInstalled: suspend (pkgName: String) -> Boolean = { true },
) {

    private val scope = CoroutineScope(Dispatchers.IO)
    private val activeJobs = ConcurrentHashMap<String, Job>()
    private val activeSteps = ConcurrentHashMap<Long, MutableStateFlow<InstallStep>>()
    private val packageMutexes = ConcurrentHashMap<String, Mutex>()
    private val extensionInstaller = Injekt.get<BasePreferences>().extensionInstaller

    private val httpClient: OkHttpClient by lazy {
        val base = Injekt.get<NetworkHelper>().client
        base.newBuilder().apply {
            interceptors().removeAll { it.javaClass.name.contains("Cloudflare", ignoreCase = true) }
        }.build()
    }

    /**
     * Adds the given extension to the downloads queue and returns an observable containing its
     * step in the installation process.
     *
     * @param url The url of the apk.
     * @param extension The extension to install.
     * @param isUpdateForPrivatelyInstalled If this is an update for a privately installed extension
     */
    fun downloadAndInstall(
        url: String,
        extension: Extension,
        isUpdateForPrivatelyInstalled: Boolean = false,
    ): Flow<InstallStep> {
        val canonicalPkg = canonicalPackageKey(extension.pkgName)
        val downloadId = positiveDownloadId(canonicalPkg)
        cancelInstall(canonicalPkg)

        val step = MutableStateFlow(InstallStep.Pending)
        activeSteps[downloadId] = step
        val pkgMutex = packageMutexes.getOrPut(canonicalPkg) { Mutex() }

        val job = scope.launch {
            pkgMutex.withLock {
                val tmpFile = File(context.cacheDir, "extension_${canonicalPkg}_${System.nanoTime()}.apk")
                try {
                    step.value = InstallStep.Downloading
                    val request = Request.Builder().url(url).build()
                    httpClient.newCall(request).execute().use { response ->
                        if (!response.isSuccessful) {
                            throw Exception("Failed to download extension (${response.code})")
                        }
                        response.body.byteStream().use { input ->
                            tmpFile.outputStream().use { output ->
                                input.copyTo(output)
                            }
                        }
                    }

                    step.value = InstallStep.Installing
                    installApk(downloadId, tmpFile, isUpdateForPrivatelyInstalled, isAnime = extension.isAnime)
                } catch (e: CancellationException) {
                    tmpFile.delete()
                    throw e
                } catch (e: Exception) {
                    tmpFile.delete()
                    if (e is InterruptedException) {
                        // Canceled
                    } else {
                        logcat(LogPriority.ERROR, e)
                        step.value = InstallStep.Error
                    }
                }
            }
        }

        activeJobs[canonicalPkg] = job

        return step.asStateFlow()
            .onCompletion {
                activeJobs.remove(canonicalPkg, job)
                activeSteps.remove(downloadId, step)
                job.cancel()
            }
    }

    /**
     * Starts an intent to install the extension at the given uri.
     *
     * @param tempFile The file of the extension to install. Delete after use.
     * @param isUpdateForPrivatelyInstalled If this install is an update for a privately installed extension
     */
    private suspend fun installApk(
        downloadId: Long,
        tempFile: File,
        isUpdateForPrivatelyInstalled: Boolean = false,
        isAnime: Boolean = false,
    ) {
        // 1-to-1 private extensions mode (Yomotsu v0.22.10+ / v0.23.0):
        // Every extension (Manga, Anime, Novel) installs atomically into app-private storage —
        // zero PackageInstaller, zero Play Protect prompts, instant 1-click install.
        installApkPrivately(downloadId, tempFile)
    }

    private suspend fun installApkPrivately(downloadId: Long, tempFile: File) {
        try {
            val pkgName = ExtensionLoader.installPrivateExtensionPackage(
                context = context,
                file = tempFile,
                notifyBroadcast = false,
            )
            if (pkgName != null && onPrivateExtensionInstalled(pkgName)) {
                updateInstallStep(downloadId, InstallStep.Installed)
            } else {
                updateInstallStep(downloadId, InstallStep.Error)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to read downloaded extension file." }
            updateInstallStep(downloadId, InstallStep.Error)
        } finally {
            tempFile.delete()
        }
    }

    /**
     * Cancels extension install and remove from download manager and installer.
     */
    fun cancelInstall(pkgName: String) {
        val canonicalPkg = canonicalPackageKey(pkgName)
        activeJobs.remove(canonicalPkg)?.cancel()
        Installer.cancelInstallQueue(context, positiveDownloadId(canonicalPkg))
    }

    /**
     * Starts an intent to uninstall the extension by the given package name.
     *
     * @param pkgName The package name of the extension to uninstall
     */
    fun uninstallApk(pkgName: String, isPrivate: Boolean = false) {
        val canonicalPkg = canonicalPackageKey(pkgName)
        if (!isPrivate && context.isPackageInstalled(canonicalPkg)) {
            @Suppress("DEPRECATION")
            val intent = Intent(Intent.ACTION_UNINSTALL_PACKAGE, "package:$canonicalPkg".toUri())
                .setFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            context.startActivity(intent)
        } else {
            ExtensionLoader.uninstallPrivateExtension(context, canonicalPkg)
            ExtensionInstallReceiver.notifyRemoved(context, canonicalPkg)
        }
    }

    /**
     * Sets the step of the installation of an extension.
     *
     * @param downloadId The id of the download.
     * @param step New install step.
     */
    fun updateInstallStep(downloadId: Long, step: InstallStep) {
        activeSteps[downloadId]?.let { it.value = step }
    }

    companion object {
        const val APK_MIME = "application/vnd.android.package-archive"
        const val EXTRA_DOWNLOAD_ID = "ExtensionInstaller.extra.DOWNLOAD_ID"
        private val SOURCE_SUFFIX_REGEX = Regex("""--?\d+$""")

        fun canonicalPackageKey(pkgName: String): String {
            val stripped = pkgName.replace(SOURCE_SUFFIX_REGEX, "")
            return if (stripped != pkgName && stripped.contains('.')) stripped else pkgName
        }

        fun positiveDownloadId(pkgName: String): Long =
            (canonicalPackageKey(pkgName).hashCode().toLong() and 0x7FFFFFFFL).coerceAtLeast(1L)
    }
}
