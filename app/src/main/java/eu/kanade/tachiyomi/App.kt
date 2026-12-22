package eu.kanade.tachiyomi

import android.annotation.SuppressLint
import android.app.Application
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.webkit.WebView
import androidx.core.content.ContextCompat
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.lifecycle.lifecycleScope
import coil3.ImageLoader
import coil3.SingletonImageLoader
import coil3.gif.AnimatedImageDecoder
import coil3.gif.GifDecoder
import coil3.memory.MemoryCache
import coil3.network.okhttp.OkHttpNetworkFetcherFactory
import coil3.request.allowRgb565
import coil3.request.crossfade
import coil3.size.Precision
import coil3.util.DebugLogger
import dev.mihon.injekt.patchInjekt
import eu.kanade.domain.DomainModule
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.sync.SyncPreferences
import eu.kanade.domain.ui.UiPreferences
import eu.kanade.domain.ui.model.setAppCompatDelegateThemeMode
import eu.kanade.tachiyomi.core.security.PrivacyPreferences
import eu.kanade.tachiyomi.crash.CrashActivity
import eu.kanade.tachiyomi.crash.GlobalExceptionHandler
import eu.kanade.tachiyomi.data.coil.BufferedSourceFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverFetcher
import eu.kanade.tachiyomi.data.coil.MangaCoverKeyer
import eu.kanade.tachiyomi.data.coil.MangaKeyer
import eu.kanade.tachiyomi.data.coil.TachiyomiImageDecoder
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.data.sync.SyncManager
import eu.kanade.tachiyomi.di.AppModule
import eu.kanade.tachiyomi.di.PreferenceModule
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.NetworkPreferences
import eu.kanade.tachiyomi.ui.base.delegate.SecureActivityDelegate
import eu.kanade.tachiyomi.util.system.DeviceUtil
import eu.kanade.tachiyomi.util.system.GLUtil
import eu.kanade.tachiyomi.util.system.WebViewUtil
import eu.kanade.tachiyomi.util.system.animatorDurationScale
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notify
import tachiyomi.i18n.pref_incognito_mode
import tachiyomi.i18n.notification_incognito_text
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import logcat.AndroidLogcatLogger
import logcat.LogPriority
import logcat.LogcatLogger
import mihon.core.migration.Migrator
import mihon.core.migration.migrations.migrations
import mihon.telemetry.TelemetryConfig
import okio.Path.Companion.toOkioPath
import org.conscrypt.Conscrypt
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.presentation.widget.WidgetManager
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.security.Security

class App : Application(), DefaultLifecycleObserver, SingletonImageLoader.Factory {

    private val basePreferences: BasePreferences by injectLazy()
    private val privacyPreferences: PrivacyPreferences by injectLazy()
    private val networkPreferences: NetworkPreferences by injectLazy()

    private val disableIncognitoReceiver = DisableIncognitoReceiver()

    @SuppressLint("LaunchActivityFromNotification")
    override fun onCreate() {
        super<Application>.onCreate()
        // The disposable native detector worker must not initialize app storage or migrations.
        if (eu.kanade.translation.detection.DbnetProcess.isWorker(this)) return
        patchInjekt()
        // TelemetryConfig.init(applicationContext) // Otimização: Telemetria externa desligada

        val currentProcessName = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            getProcessName()
        } else {
            runCatching {
                val am = getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager
                val myPid = android.os.Process.myPid()
                am?.runningAppProcesses?.firstOrNull { it.pid == myPid }?.processName
            }.getOrNull()
        }
        val isErrorHandlerProcess = currentProcessName?.endsWith(":error_handler") == true

        if (!isErrorHandlerProcess) {
            GlobalExceptionHandler.initialize(applicationContext, CrashActivity::class.java)
        }

        // TLS 1.3 support for Android < 10
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) {
            Security.insertProviderAt(Conscrypt.newProvider(), 1)
        }

        // Avoid potential crashes
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            if (currentProcessName != null && packageName != currentProcessName) {
                WebView.setDataDirectorySuffix(currentProcessName)
            }
        }

        Injekt.importModule(PreferenceModule(this))
        Injekt.importModule(AppModule(this, isPrimaryProcess = !isErrorHandlerProcess))
        Injekt.importModule(DomainModule())
        runCatching {
            val translationPrefs = Injekt.get<tachiyomi.domain.translation.TranslationPreferences>()
            translationPrefs.ensureRodada034DefaultsMigrated()
            translationPrefs.ensureRodada050DefaultsMigrated()
        }

        setAppCompatDelegateThemeMode(Injekt.get<UiPreferences>().themeMode.get())

        if (!LogcatLogger.isInstalled) {
            val minLogPriority = when {
                networkPreferences.verboseLogging.get() -> LogPriority.VERBOSE
                BuildConfig.DEBUG -> LogPriority.DEBUG
                else -> LogPriority.INFO
            }
            LogcatLogger.install()
            LogcatLogger.loggers += AndroidLogcatLogger(minLogPriority)
        }

        if (isErrorHandlerProcess) {
            return
        }

        // Start IO warmup strictly AFTER PreferenceModule, AppModule, and DomainModule are registered.
        // Keep cold-start path focused on DB + HTTP client; defer heavy extension/download scans so
        // the first Library frame renders without IO/classloading contention.
        val warmupScope = CoroutineScope(kotlinx.coroutines.SupervisorJob() + Dispatchers.IO)
        warmupScope.launch { runCatching { Injekt.get<tachiyomi.data.Database>() }.onFailure { logcat(LogPriority.WARN, it) { "Warmup Database failed" } } }
        warmupScope.launch { runCatching { Injekt.get<NetworkHelper>() }.onFailure { logcat(LogPriority.WARN, it) { "Warmup NetworkHelper failed" } } }
        warmupScope.launch {
            runCatching { setupNotificationChannels() }
                .onFailure { logcat(LogPriority.WARN, it) { "Notification channels init failed" } }
            kotlinx.coroutines.delay(450L)
            runCatching { Injekt.get<tachiyomi.domain.source.service.SourceManager>() }.onFailure { logcat(LogPriority.WARN, it) { "Warmup SourceManager failed" } }
            runCatching { Injekt.get<eu.kanade.tachiyomi.data.download.DownloadManager>() }.onFailure { logcat(LogPriority.WARN, it) { "Warmup DownloadManager failed" } }
        }

        ProcessLifecycleOwner.get().lifecycle.addObserver(this)

        val scope = ProcessLifecycleOwner.get().lifecycleScope

        // Show notification to disable Incognito Mode when it's enabled
        basePreferences.incognitoMode.changes()
            .onEach { enabled ->
                if (enabled) {
                    disableIncognitoReceiver.register()
                    notify(
                        Notifications.ID_INCOGNITO_MODE,
                        Notifications.CHANNEL_INCOGNITO_MODE,
                    ) {
                        setContentTitle(stringResource(MR.strings.pref_incognito_mode))
                        setContentText(stringResource(MR.strings.notification_incognito_text))
                        setSmallIcon(R.drawable.ic_glasses_24dp)
                        setOngoing(true)

                        val pendingIntent = PendingIntent.getBroadcast(
                            this@App,
                            0,
                            Intent(ACTION_DISABLE_INCOGNITO_MODE).setPackage(BuildConfig.APPLICATION_ID),
                            PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE,
                        )
                        setContentIntent(pendingIntent)
                    }
                } else {
                    disableIncognitoReceiver.unregister()
                    cancelNotification(Notifications.ID_INCOGNITO_MODE)
                }
            }
            .launchIn(scope)

        privacyPreferences.analytics
            .changes()
            .onEach(TelemetryConfig::setAnalyticsEnabled)
            .launchIn(scope)

        privacyPreferences.crashlytics
            .changes()
            .onEach(TelemetryConfig::setCrashlyticsEnabled)
            .launchIn(scope)

        basePreferences.hardwareBitmapThreshold.let { preference ->
            if (!preference.isSet()) {
                warmupScope.launch(Dispatchers.Default) {
                    runCatching {
                        if (!preference.isSet()) preference.set(GLUtil.DEVICE_TEXTURE_LIMIT)
                    }
                }
            }
        }

        basePreferences.hardwareBitmapThreshold.changes()
            .onEach { ImageUtil.hardwareBitmapThreshold = it }
            .launchIn(scope)

        // Updates widget update (deferred off cold-start main thread)
        warmupScope.launch {
            kotlinx.coroutines.delay(1_200L)
            runCatching { WidgetManager(Injekt.get(), Injekt.get()).apply { init(scope) } }
                .onFailure { logcat(LogPriority.WARN, it) { "WidgetManager init failed" } }
        }

        initializeMigrator()

        val syncPreferences = Injekt.get<SyncPreferences>()
        if (syncPreferences.isEnabled() && syncPreferences.syncOnAppStart().get()) {
            warmupScope.launch {
                Migrator.await()
                SyncManager(this@App).syncData()
            }
        }

        if (!eu.kanade.translation.detection.DbnetProcess.isWorker(this)) {
            warmupScope.launch {
                kotlinx.coroutines.delay(1_500L)
                eu.kanade.translation.OcrChapterCheckpointStore.pruneStale(this@App)
                runCatching {
                    val downloadManager = Injekt.get<eu.kanade.tachiyomi.data.download.DownloadManager>()
                    downloadManager.awaitQueueRestore()
                    if (!downloadManager.isPaused &&
                        downloadManager.queueState.value.isNotEmpty() &&
                        !eu.kanade.tachiyomi.data.download.DownloadJob.isRunning(this@App)
                    ) {
                        downloadManager.startDownloads()
                    }
                }
                runCatching {
                    val translationManager = Injekt.get<eu.kanade.translation.TranslationManager>()
                    translationManager.ensureQueueRestored()
                    if (!translationManager.isPaused && translationManager.hasNonPausedResumableJobs()) {
                        val now = System.currentTimeMillis()
                        val runnableNow = translationManager.queueState.value.any { t ->
                            t.status != eu.kanade.translation.model.Translation.State.TRANSLATED &&
                                t.status != eu.kanade.translation.model.Translation.State.ERROR &&
                                t.progress.stage != eu.kanade.translation.model.TranslationStage.PAUSED &&
                                t.progress.stage != eu.kanade.translation.model.TranslationStage.WAITING_NETWORK &&
                                (t.progress.stage != eu.kanade.translation.model.TranslationStage.WAITING_TRANSLATOR ||
                                    (t.progress.resumeAtMs ?: 0L) <= now)
                        }
                        if (runnableNow) {
                            translationManager.startTranslation()
                        } else {
                            val waitingNetworkOnly = translationManager.queueState.value.all { t ->
                                t.progress.stage == eu.kanade.translation.model.TranslationStage.WAITING_NETWORK ||
                                    t.progress.stage == eu.kanade.translation.model.TranslationStage.PAUSED
                            }
                            val nextResume = translationManager.queueState.value
                                .mapNotNull { it.progress.resumeAtMs }
                                .minOrNull()
                            val delayMs = if (nextResume != null) (nextResume - now).coerceAtLeast(2_000L) else 5_000L
                            eu.kanade.translation.TranslationJob.scheduleDelayedResume(
                                this@App,
                                delayMs = delayMs,
                                requireNetwork = waitingNetworkOnly,
                            )
                        }
                    }
                }
                runCatching {
                    val novelQueue = eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.batchQueue
                    val hasPendingNovels = novelQueue.items.value.any {
                        it.status == eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueStatus.PENDING ||
                            it.status == eu.kanade.tachiyomi.extension.novel.translation.NovelBatchQueueStatus.RUNNING
                    }
                    if (hasPendingNovels) {
                        eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationJob.start(this@App)
                    }
                }
            }
        }
    }

    private fun initializeMigrator() {
        val preferenceStore = Injekt.get<PreferenceStore>()
        val preference = preferenceStore.getInt(Preference.appStateKey("last_version_code"), 0)
        logcat { "Migration from ${preference.get()} to ${BuildConfig.VERSION_CODE}" }
        Migrator.initialize(
            old = preference.get(),
            new = BuildConfig.VERSION_CODE,
            migrations = migrations,
            onMigrationComplete = {
                logcat { "Updating last version to ${BuildConfig.VERSION_CODE}" }
                preference.set(BuildConfig.VERSION_CODE)
            },
        )
    }

    override fun newImageLoader(context: Context): ImageLoader {
        return ImageLoader.Builder(this).apply {
            val callFactoryLazy = lazy { Injekt.get<NetworkHelper>().client }
            components {
                // NetworkFetcher.Factory
                add(OkHttpNetworkFetcherFactory(callFactoryLazy::value))
                // Decoder.Factory (prefer native AnimatedImageDecoder on API 28+ before software GifDecoder)
                if (Build.VERSION.SDK_INT >= 28) {
                    add(AnimatedImageDecoder.Factory())
                }
                add(GifDecoder.Factory())
                add(TachiyomiImageDecoder.Factory())
                // Fetcher.Factory
                add(BufferedSourceFetcher.Factory())
                add(MangaCoverFetcher.MangaCoverFactory(callFactoryLazy))
                add(MangaCoverFetcher.MangaFactory(callFactoryLazy))
                // Keyer
                add(MangaCoverKeyer())
                add(MangaKeyer())
            }

            val uiPrefs = Injekt.get<UiPreferences>()
            val adaptive = eu.kanade.domain.ui.model.DevicePerformanceTier.resolveAdaptiveProfile(
                context = context,
                profile = uiPrefs.performanceProfile.get(),
                customReducedCache = uiPrefs.reducedImageCache.get(),
                customLowConcurrency = uiPrefs.lowConcurrencyMode.get(),
                animationsEnabled = this@App.animatorDurationScale > 0f,
            )

            memoryCache(
                MemoryCache.Builder()
                    .maxSizePercent(context, adaptive.memoryCachePercent)
                    .build(),
            )

            // Covers are the bulk of the browsing traffic; keep them on disk so a cold start and
            // scrolling do not refetch everything.
            diskCache {
                coil3.disk.DiskCache.Builder()
                    .directory(cacheDir.resolve("image_cache").toOkioPath())
                    .maxSizeBytes(adaptive.diskCacheBytes)
                    .build()
            }

            val crossfadeMs = if (!adaptive.allowCoverCrossfade) 0 else (120 * this@App.animatorDurationScale).toInt()
            crossfade(crossfadeMs)
            allowRgb565(true) // Otimização: Força uso de memória reduzida (capinhas leves)
            precision(Precision.INEXACT) // Reaproveita bitmaps próximos sem reamostragem exata em grids
            if (networkPreferences.verboseLogging.get()) logger(DebugLogger())

            // Adaptive parallelism eliminates cover decode starvation without flooding weak CPUs
            fetcherCoroutineContext(Dispatchers.IO.limitedParallelism(adaptive.coilFetcherParallelism))
            decoderCoroutineContext(Dispatchers.IO.limitedParallelism(adaptive.coilDecoderParallelism))
        }
            .build()
    }

    override fun onStart(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStart()
    }

    override fun onStop(owner: LifecycleOwner) {
        SecureActivityDelegate.onApplicationStopped()
        if (eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager.hasActiveInstance) {
            runCatching {
                Injekt.get<eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager>().clearPresence()
            }
        }
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        if (eu.kanade.translation.detection.DbnetProcess.isWorker(this)) return
        eu.kanade.translation.TranslationManager.trimMemoryIfInitialized(level)
        if (level >= TRIM_MEMORY_RUNNING_LOW) {
            runCatching { eu.kanade.tachiyomi.extension.novel.translation.NovelTranslator.clearMemoryCache() }
        }
        if (level >= TRIM_MEMORY_BACKGROUND) {
            runCatching { coil3.SingletonImageLoader.get(this).memoryCache?.clear() }
            runCatching { Injekt.get<eu.kanade.tachiyomi.extension.ExtensionManager>().clearTransientCaches() }
            runCatching { eu.kanade.presentation.browse.components.clearInstalledExtensionIconCache() }
            runCatching { eu.kanade.tachiyomi.data.discord.DiscordExternalAssetResolver.clearCache() }
            runCatching { eu.kanade.tachiyomi.data.recommendations.RecommendationsRepository.clearCache() }
            if (eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager.hasActiveInstance) {
                runCatching { Injekt.get<eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager>().clearTransientCaches() }
            }
        } else if (level >= TRIM_MEMORY_UI_HIDDEN) {
            runCatching {
                val memCache = coil3.SingletonImageLoader.get(this).memoryCache ?: return@runCatching
                memCache.trimToSize(memCache.size / 2)
            }
            runCatching { eu.kanade.presentation.browse.components.trimInstalledExtensionIconCache() }
        }
    }

    private fun setupNotificationChannels() {
        try {
            Notifications.createChannels(this)
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to modify notification channels" }
        }
    }

    private inner class DisableIncognitoReceiver : BroadcastReceiver() {
        private var registered = false

        override fun onReceive(context: Context, intent: Intent) {
            basePreferences.incognitoMode.set(false)
        }

        fun register() {
            if (!registered) {
                ContextCompat.registerReceiver(
                    this@App,
                    this,
                    IntentFilter(ACTION_DISABLE_INCOGNITO_MODE),
                    ContextCompat.RECEIVER_NOT_EXPORTED,
                )
                registered = true
            }
        }

        fun unregister() {
            if (registered) {
                unregisterReceiver(this)
                registered = false
            }
        }
    }
}

private const val ACTION_DISABLE_INCOGNITO_MODE = "tachi.action.DISABLE_INCOGNITO_MODE"
