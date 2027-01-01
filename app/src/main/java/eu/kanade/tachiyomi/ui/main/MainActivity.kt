package eu.kanade.tachiyomi.ui.main

import android.animation.ValueAnimator
import android.app.SearchManager
import android.app.assist.AssistContent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.enableEdgeToEdge
import androidx.compose.foundation.background
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.windowInsetsBottomHeight
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.OpenInNew
import androidx.compose.material.icons.filled.VolunteerActivism
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.unit.dp
import androidx.core.animation.doOnEnd
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.core.util.Consumer
import androidx.interpolator.view.animation.FastOutSlowInInterpolator
import androidx.interpolator.view.animation.LinearOutSlowInInterpolator
import androidx.lifecycle.lifecycleScope
import cafe.adriel.voyager.navigator.LocalNavigator
import cafe.adriel.voyager.navigator.Navigator
import cafe.adriel.voyager.navigator.NavigatorDisposeBehavior
import cafe.adriel.voyager.navigator.currentOrThrow
import eu.kanade.domain.base.BasePreferences
import eu.kanade.domain.source.interactor.GetIncognitoState
import eu.kanade.presentation.components.AdaptiveSheet
import eu.kanade.presentation.components.AppStateBanners
import eu.kanade.presentation.components.DownloadedOnlyBannerBackgroundColor
import eu.kanade.presentation.components.IncognitoModeBannerBackgroundColor
import eu.kanade.presentation.components.IndexingBannerBackgroundColor
import eu.kanade.presentation.more.settings.screen.browse.ExtensionStoresScreen
import eu.kanade.presentation.more.settings.screen.data.RestoreBackupScreen
import eu.kanade.presentation.more.settings.screen.localizedTranslatorLabel
import eu.kanade.presentation.util.AssistContentScreen
import eu.kanade.presentation.util.DefaultNavigatorScreenTransition
import eu.kanade.tachiyomi.BuildConfig
import eu.kanade.tachiyomi.data.cache.ChapterCache
import eu.kanade.tachiyomi.data.download.DownloadCache
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.updater.AppUpdateChecker
import eu.kanade.tachiyomi.extension.api.ExtensionApi
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.browse.source.browse.BrowseSourceScreen
import eu.kanade.tachiyomi.ui.browse.source.globalsearch.GlobalSearchScreen
import eu.kanade.tachiyomi.ui.deeplink.DeepLinkScreen
import eu.kanade.tachiyomi.ui.home.HomeScreen
import eu.kanade.tachiyomi.ui.manga.MangaScreen
import eu.kanade.tachiyomi.ui.more.NewUpdateScreen
import eu.kanade.tachiyomi.ui.more.OnboardingScreen
import eu.kanade.tachiyomi.ui.setting.SettingsScreen
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.tachiyomi.util.system.getParcelableExtraCompat
import eu.kanade.tachiyomi.util.system.isBenchmarkBuildType
import eu.kanade.tachiyomi.util.system.isNavigationBarNeedsScrim
import eu.kanade.tachiyomi.util.system.openInBrowser
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.tachiyomi.util.system.updaterEnabled
import eu.kanade.tachiyomi.util.view.setComposeContent
import android.text.format.Formatter
import androidx.compose.material3.ButtonDefaults
import eu.kanade.translation.recognizer.OcrModelManager
import eu.kanade.translation.translator.TextTranslators
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import logcat.LogPriority
import mihon.core.migration.Migrator
import mihon.feature.support.SupportUsScreen
import tachiyomi.core.common.Constants
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.library.service.LibraryPreferences
import tachiyomi.domain.release.interactor.GetApplicationRelease
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.MR
import tachiyomi.i18n.at.ATMR
import tachiyomi.i18n.at.dialog_online_consent_accept
import tachiyomi.i18n.at.dialog_online_consent_body
import tachiyomi.i18n.at.dialog_online_consent_title
import tachiyomi.i18n.at.dialog_online_consent_use_offline
import tachiyomi.i18n.donationCampaign_contactPlatform
import tachiyomi.i18n.donationCampaign_dismiss
import tachiyomi.i18n.donationCampaign_paragraph1
import tachiyomi.i18n.donationCampaign_paragraph2
import tachiyomi.i18n.donationCampaign_paragraph3
import tachiyomi.i18n.donationCampaign_title
import tachiyomi.i18n.label_support_us
import tachiyomi.presentation.core.components.material.Scaffold
import tachiyomi.presentation.core.components.material.padding
import tachiyomi.presentation.core.i18n.stringResource
import tachiyomi.presentation.core.util.collectAsState
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import kotlin.time.Clock
import kotlin.time.Duration.Companion.days
import kotlin.time.Instant
import kotlin.time.times
import tachiyomi.i18n.at.dialog_local_models_body
import tachiyomi.i18n.at.dialog_local_models_install
import tachiyomi.i18n.at.dialog_local_models_later
import tachiyomi.i18n.at.dialog_local_models_title

class MainActivity : BaseActivity() {

    private val libraryPreferences: LibraryPreferences by injectLazy()
    private val preferences: BasePreferences by injectLazy()
    private val translationPreferences: TranslationPreferences by injectLazy()

    private val downloadCache: DownloadCache by injectLazy()
    private val chapterCache: ChapterCache by injectLazy()

    private val getIncognitoState: GetIncognitoState by injectLazy()

    // To be checked by splash screen. If true then splash screen will be removed.
    var ready = false

    private var navigator: Navigator? = null

    init {
        registerSecureActivity(this)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        val isLaunch = savedInstanceState == null

        // Prevent splash screen showing up on configuration changes
        val splashScreen = if (isLaunch) installSplashScreen() else null

        super.onCreate(savedInstanceState)

        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.dark(Color.TRANSPARENT),
        )

        Migrator.awaitAndRelease()

        // Do not let the launcher create a new activity http://stackoverflow.com/questions/16283079
        if (!isTaskRoot) {
            finish()
            return
        }

        setComposeContent {
            val context = LocalContext.current

            // Adapted from Yōmotsu v0.24.0 (Apache-2.0): keep initial startup reads off the main thread.
            var incognito by remember { mutableStateOf(false) }
            LaunchedEffect(Unit) {
                incognito = withContext(Dispatchers.IO) { getIncognitoState.await(null) }
            }
            val downloadOnly by preferences.downloadedOnly.collectAsState()
            val indexing by produceState(initialValue = false, downloadCache) {
                withContext(Dispatchers.IO) {
                    downloadCache.isInitializing.collectLatest { value = it }
                }
            }

            val isAppDark = MaterialTheme.colorScheme.surface.luminance() <= 0.5f
            val statusBarBackgroundColor = when {
                indexing -> IndexingBannerBackgroundColor
                downloadOnly -> DownloadedOnlyBannerBackgroundColor
                incognito -> IncognitoModeBannerBackgroundColor
                else -> MaterialTheme.colorScheme.surface
            }
            val lightStatusBars = statusBarBackgroundColor.luminance() > 0.5f
            LaunchedEffect(isAppDark, lightStatusBars) {
                // Draw edge-to-edge with fully transparent system bars (no dark scrim line in light mode).
                val lightStyle = SystemBarStyle.light(Color.TRANSPARENT, Color.TRANSPARENT)
                val darkStyle = SystemBarStyle.dark(Color.TRANSPARENT)
                enableEdgeToEdge(
                    statusBarStyle = if (lightStatusBars) lightStyle else darkStyle,
                    navigationBarStyle = if (isAppDark) darkStyle else lightStyle,
                )
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                    window.isStatusBarContrastEnforced = false
                    window.isNavigationBarContrastEnforced = false
                }
            }

            Navigator(
                screen = HomeScreen,
                disposeBehavior = NavigatorDisposeBehavior(disposeNestedNavigators = false, disposeSteps = true),
            ) { navigator ->
                LaunchedEffect(navigator) {
                    this@MainActivity.navigator = navigator

                    if (isLaunch) {
                        // Set start screen
                        handleIntentAction(intent, navigator)

                        // Reset Incognito Mode on relaunch
                        preferences.incognitoMode.set(false)
                    }
                }
                LaunchedEffect(navigator.lastItem) {
                    (navigator.lastItem as? BrowseSourceScreen)?.sourceId
                        .let(getIncognitoState::subscribe)
                        .flowOn(Dispatchers.IO)
                        .collectLatest { incognito = it }
                }

                val scaffoldInsets = WindowInsets.navigationBars.only(WindowInsetsSides.Horizontal)
                Scaffold(
                    topBar = {
                        AppStateBanners(
                            downloadedOnlyMode = downloadOnly,
                            incognitoMode = incognito,
                            indexing = indexing,
                            modifier = Modifier.windowInsetsPadding(scaffoldInsets),
                        )
                    },
                    contentWindowInsets = scaffoldInsets,
                ) { contentPadding ->
                    // Consume insets already used by app state banners
                    Box {
                        // Shows current screen
                        DefaultNavigatorScreenTransition(
                            navigator = navigator,
                            modifier = Modifier
                                .padding(contentPadding)
                                .consumeWindowInsets(contentPadding),
                        )

                        eu.kanade.tachiyomi.ui.profile.AchievementUnlockBannerHost(
                            modifier = Modifier
                                .align(Alignment.BottomCenter)
                                .padding(bottom = 96.dp),
                        )

                        // Draw navigation bar scrim when needed, except behind HomeScreen's floating bottom pill.
                        val currentItem = navigator.lastItem
                        if (remember { isNavigationBarNeedsScrim() } && currentItem !is HomeScreen) {
                            Spacer(
                                modifier = Modifier
                                    .align(Alignment.BottomCenter)
                                    .fillMaxWidth()
                                    .windowInsetsBottomHeight(WindowInsets.navigationBars)
                                    .alpha(0.8f)
                                    .background(MaterialTheme.colorScheme.surfaceContainer),
                            )
                        }
                    }
                }

                // Pop source-related screens when incognito mode is turned off
                LaunchedEffect(Unit) {
                    preferences.incognitoMode.changes()
                        .drop(1)
                        .filter { !it }
                        .onEach {
                            val currentScreen = navigator.lastItem
                            if (currentScreen is BrowseSourceScreen ||
                                (currentScreen is MangaScreen && currentScreen.fromSource)
                            ) {
                                navigator.popUntilRoot()
                            }
                        }
                        .launchIn(this)
                }

                HandleOnNewIntent(context = context, navigator = navigator)

                if (!isBenchmarkBuildType) {
                    CheckForUpdates()
                    ShowOnboarding()
                    ShowInitialOnlineTranslationConsent(navigator = navigator)
                    ShowDonationCampaign()
                }
            }
        }

        val startTime = System.currentTimeMillis()
        splashScreen?.setKeepOnScreenCondition {
            val elapsed = System.currentTimeMillis() - startTime
            !ready && elapsed <= SPLASH_MAX_DURATION
        }
        setSplashScreenExitAnimation(splashScreen)

        if (isLaunch && libraryPreferences.autoClearChapterCache.get()) {
            lifecycleScope.launchIO {
                chapterCache.clear()
            }
        }
    }

    override fun onProvideAssistContent(outContent: AssistContent) {
        super.onProvideAssistContent(outContent)
        when (val screen = navigator?.lastItem) {
            is AssistContentScreen -> {
                screen.onProvideAssistUrl()?.let { outContent.webUri = it.toUri() }
            }
        }
    }

    override fun reportFullyDrawn() {
        try {
            super.reportFullyDrawn()
        } catch (e: SecurityException) {
            // Some Samsung Android 9 to 11 builds deny the platform's fully drawn broadcast
            // and the report only feeds startup metrics, so it shouldn't crash the app
            logcat(LogPriority.WARN, e)
        }
    }

    @Composable
    private fun HandleOnNewIntent(context: Context, navigator: Navigator) {
        LaunchedEffect(Unit) {
            callbackFlow {
                val componentActivity = context as ComponentActivity
                val consumer = Consumer<Intent> { trySend(it) }
                componentActivity.addOnNewIntentListener(consumer)
                awaitClose { componentActivity.removeOnNewIntentListener(consumer) }
            }
                .collectLatest { handleIntentAction(it, navigator) }
        }
    }

    @Composable
    private fun CheckForUpdates() {
        val context = LocalContext.current
        val navigator = LocalNavigator.currentOrThrow

        // App updates (deferred so cold-start UI & Library load without network/CPU contention)
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(3_000L)
            if (updaterEnabled) {
                try {
                    val result = AppUpdateChecker().checkForUpdate()
                    if (
                        result is GetApplicationRelease.Result.NewUpdate &&
                        result.release.version != preferences.skippedAppUpdate.get()
                    ) {
                        val updateScreen = NewUpdateScreen(
                            versionName = result.release.version,
                            changelogInfo = result.release.info,
                            releaseLink = result.release.releaseLink,
                            downloadLink = result.release.downloadLink,
                        )
                        navigator.push(updateScreen)
                    }
                } catch (e: Exception) {
                    logcat(LogPriority.ERROR, e)
                }
            }
        }

        // Extensions updates (deferred to avoid multi-MB protobuf parsing during Library startup)
        LaunchedEffect(Unit) {
            kotlinx.coroutines.delay(4_500L)
            try {
                ExtensionApi().checkForUpdates(context)
            } catch (e: Exception) {
                logcat(LogPriority.ERROR, e)
            }
        }
    }

    @Composable
    private fun ShowOnboarding() {
        val navigator = LocalNavigator.currentOrThrow

        LaunchedEffect(Unit) {
            if (!preferences.shownOnboardingFlow.get() && navigator.lastItem !is OnboardingScreen) {
                navigator.push(OnboardingScreen())
            }
        }
    }

    @Composable
    private fun ShowInitialOnlineTranslationConsent(navigator: Navigator) {
        val context = LocalContext.current
        val onboardingShown by preferences.shownOnboardingFlow.collectAsState()
        val consentGranted by translationPreferences.onlineTranslationConsentGranted().collectAsState()
        val wasPrompted by translationPreferences.onlineTranslationConsentPrompted().collectAsState()
        val localModelsPrompted by translationPreferences.localModelsPrompted().collectAsState()
        val strictOffline by translationPreferences.translationStrictOfflineMode().collectAsState()
        val engineIdx by translationPreferences.translationEngine().collectAsState()
        val selectedEngine = TextTranslators.entries.getOrNull(engineIdx) ?: TextTranslators.MEGA
        val isConsentExplicitlySet = translationPreferences.onlineTranslationConsentGranted().isSet()
        val modelManager = remember(context) { OcrModelManager.getInstance(context) }
        val modelPacks by modelManager.packs.collectAsState()
        val essentialInstalled = remember(modelPacks) { modelManager.areEssentialLocalModelsInstalled() }
        val estimatedBundleSize = remember(context, modelPacks) {
            Formatter.formatShortFileSize(context, modelManager.essentialLocalBundleTotalBytes())
        }

        val showOnlinePopup = shouldPromptInitialOnlineConsent(
            onboardingShown = onboardingShown,
            isOnOnboardingScreen = navigator.lastItem is OnboardingScreen,
            isConsentGranted = consentGranted,
            isConsentExplicitlySet = isConsentExplicitlySet,
            wasPrompted = wasPrompted,
            strictOffline = strictOffline,
            isEngineLocalOffline = selectedEngine.isLocalOffline,
        )
        val onlinePromptFinished = wasPrompted || isConsentExplicitlySet || consentGranted || strictOffline || selectedEngine.isLocalOffline
        val showLocalModelsPopup = !showOnlinePopup && shouldPromptInitialLocalModels(
            onboardingShown = onboardingShown,
            isOnOnboardingScreen = navigator.lastItem is OnboardingScreen,
            onlineConsentFinished = onlinePromptFinished,
            localModelsPrompted = localModelsPrompted,
            essentialModelsInstalled = essentialInstalled,
        )

        if (showOnlinePopup) {
            AlertDialog(
                onDismissRequest = {
                    translationPreferences.onlineTranslationConsentGranted().set(false)
                    translationPreferences.userDeclinedOnlineTranslation().set(true)
                    translationPreferences.onlineTranslationConsentPrompted().set(true)
                },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                title = { Text(stringResource(ATMR.strings.dialog_online_consent_title)) },
                text = {
                    Text(
                        stringResource(
                            ATMR.strings.dialog_online_consent_body,
                            localizedTranslatorLabel(selectedEngine),
                        ),
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            translationPreferences.onlineTranslationConsentGranted().set(true)
                            translationPreferences.userDeclinedOnlineTranslation().set(false)
                            translationPreferences.onlineTranslationConsentPrompted().set(true)
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.tertiary,
                            contentColor = MaterialTheme.colorScheme.onTertiary,
                        ),
                    ) {
                        Text(stringResource(ATMR.strings.dialog_online_consent_accept))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            translationPreferences.onlineTranslationConsentGranted().set(false)
                            translationPreferences.userDeclinedOnlineTranslation().set(true)
                            translationPreferences.onlineTranslationConsentPrompted().set(true)
                        },
                    ) {
                        Text(
                            text = stringResource(ATMR.strings.dialog_online_consent_use_offline),
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                },
            )
        } else if (showLocalModelsPopup) {
            AlertDialog(
                onDismissRequest = {
                    translationPreferences.localModelsPrompted().set(true)
                },
                containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
                title = { Text(stringResource(ATMR.strings.dialog_local_models_title)) },
                text = {
                    Text(
                        stringResource(
                            ATMR.strings.dialog_local_models_body,
                            estimatedBundleSize,
                        ),
                    )
                },
                confirmButton = {
                    Button(
                        onClick = {
                            translationPreferences.localModelsPrompted().set(true)
                            modelManager.downloadEssentialLocalBundle()
                        },
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.tertiary,
                            contentColor = MaterialTheme.colorScheme.onTertiary,
                        ),
                    ) {
                        Text(stringResource(ATMR.strings.dialog_local_models_install))
                    }
                },
                dismissButton = {
                    TextButton(
                        onClick = {
                            translationPreferences.localModelsPrompted().set(true)
                        },
                    ) {
                        Text(
                            text = stringResource(ATMR.strings.dialog_local_models_later),
                            color = MaterialTheme.colorScheme.secondary,
                        )
                    }
                },
            )
        }
    }

    @Composable
    private fun ShowDonationCampaign() {
        val navigator = LocalNavigator.currentOrThrow

        var showCampaign by remember { mutableStateOf(false) }
        if (showCampaign) {
            val uriHandler = LocalUriHandler.current
            val dismissSupportMessage = {
                preferences.donationCampaignShown.set(true)
                showCampaign = false
            }
            AdaptiveSheet(
                onDismissRequest = dismissSupportMessage,
                enableImplicitDismiss = false,
            ) {
                Column {
                    Spacer(modifier = Modifier.height(16.dp))
                    Column(
                        modifier = Modifier
                            .verticalScroll(rememberScrollState())
                            .padding(16.dp)
                            .weight(1f, fill = false)
                            .fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(
                            text = stringResource(MR.strings.donationCampaign_title),
                            color = MaterialTheme.colorScheme.primary,
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        Text(
                            text = stringResource(MR.strings.donationCampaign_paragraph1),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(MR.strings.donationCampaign_paragraph2),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                        Text(
                            text = stringResource(MR.strings.donationCampaign_paragraph3),
                            style = MaterialTheme.typography.bodyMedium,
                        )
                    }

                    HorizontalDivider()

                    Button(
                        modifier = Modifier
                            .padding(top = MaterialTheme.padding.small)
                            .padding(horizontal = MaterialTheme.padding.medium)
                            .fillMaxWidth(),
                        onClick = {
                            navigator.push(SupportUsScreen())
                            dismissSupportMessage()
                        },
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                        ) {
                            Icon(
                                imageVector = Icons.Default.VolunteerActivism,
                                contentDescription = null,
                            )
                            Text(
                                text = stringResource(MR.strings.label_support_us),
                                color = MaterialTheme.colorScheme.onPrimary,
                            )
                        }
                    }
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                        modifier = Modifier
                            .padding(bottom = MaterialTheme.padding.small)
                            .padding(horizontal = MaterialTheme.padding.medium),
                    ) {
                        OutlinedButton(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            onClick = { uriHandler.openUri(Constants.URL_DISCORD) },
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(MaterialTheme.padding.small),
                            ) {
                                Text(
                                    text = stringResource(MR.strings.donationCampaign_contactPlatform),
                                )
                                Icon(
                                    imageVector = Icons.AutoMirrored.Default.OpenInNew,
                                    contentDescription = null,
                                )
                            }
                        }
                        OutlinedButton(
                            modifier = Modifier
                                .fillMaxWidth()
                                .weight(1f),
                            onClick = dismissSupportMessage,
                        ) {
                            Text(
                                text = stringResource(MR.strings.donationCampaign_dismiss),
                            )
                        }
                    }
                }
            }
        }

        LaunchedEffect(Unit) {
            // The upstream donation campaign belongs to the upstream developer; Nox does not show it.
            showCampaign = false
        }
    }

    /**
     * Sets custom splash screen exit animation on devices prior to Android 12.
     *
     * When custom animation is used, status and navigation bar color will be set to transparent and will be restored
     * after the animation is finished.
     */
    @Suppress("Deprecation")
    private fun setSplashScreenExitAnimation(splashScreen: SplashScreen?) {
        val root = findViewById<View>(android.R.id.content)
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S && splashScreen != null) {
            window.statusBarColor = Color.TRANSPARENT
            window.navigationBarColor = Color.TRANSPARENT

            splashScreen.setOnExitAnimationListener { splashProvider ->
                // For some reason the SplashScreen applies (incorrect) Y translation to the iconView
                splashProvider.iconView.translationY = 0F

                val activityAnim = ValueAnimator.ofFloat(1F, 0F).apply {
                    interpolator = LinearOutSlowInInterpolator()
                    duration = SPLASH_EXIT_ANIM_DURATION
                    addUpdateListener { va ->
                        val value = va.animatedValue as Float
                        root.translationY = value * 16.dpToPx
                    }
                }

                val splashAnim = ValueAnimator.ofFloat(1F, 0F).apply {
                    interpolator = FastOutSlowInInterpolator()
                    duration = SPLASH_EXIT_ANIM_DURATION
                    addUpdateListener { va ->
                        val value = va.animatedValue as Float
                        splashProvider.view.alpha = value
                    }
                    doOnEnd {
                        splashProvider.remove()
                    }
                }

                activityAnim.start()
                splashAnim.start()
            }
        }
    }

    private fun handleIntentAction(intent: Intent, navigator: Navigator): Boolean {
        // Benchmark/e2e hooks write files and run OCR; they must not be reachable from another app
        // in a release build.
        if (!BuildConfig.DEBUG && intent.action?.startsWith("org.projectnox.nox.RUN_") == true) {
            logcat(LogPriority.WARN) { "Ignoring benchmark intent on a release build" }
            return false
        }

        val notificationId = intent.getIntExtra("notificationId", -1)
        if (notificationId > -1) {
            NotificationReceiver.dismissNotification(
                applicationContext,
                notificationId,
                intent.getIntExtra("groupId", 0),
            )
        }

        val tabToOpen = when (intent.action) {
            Constants.SHORTCUT_LIBRARY -> HomeScreen.Tab.Library()
            Constants.SHORTCUT_MANGA -> {
                val idToOpen = intent.extras?.getLong(Constants.MANGA_EXTRA) ?: return false
                navigator.popUntilRoot()
                HomeScreen.Tab.Library(idToOpen)
            }
            Constants.SHORTCUT_UPDATES -> HomeScreen.Tab.Updates
            Constants.SHORTCUT_HISTORY -> HomeScreen.Tab.History
            Constants.SHORTCUT_SOURCES -> HomeScreen.Tab.Browse(false)
            Constants.SHORTCUT_EXTENSIONS -> HomeScreen.Tab.Browse(true)
            Constants.SHORTCUT_DOWNLOADS -> {
                navigator.popUntilRoot()
                HomeScreen.Tab.More(toDownloads = true)
            }
            ACTION_OPEN_TRANSLATION_QUEUE -> {
                navigator.popUntilRoot()
                navigator.push(eu.kanade.tachiyomi.ui.translation.TranslationQueueScreen)
                null
            }
            INTENT_OPEN_URL -> {
                val url = intent.getStringExtra(INTENT_OPEN_URL_VALUE)
                if (isSafeHttpUrl(url)) {
                    openInBrowser(url!!, forceDefaultBrowser = false)
                }
                null
            }
            INTENT_OPEN_ERROR_LOG -> {
                val uri = intent.getParcelableExtraCompat<Uri>(INTENT_ERROR_LOG_URI)
                openInternalContentUri(uri, "text/plain")
                null
            }
            INTENT_OPEN_VIEW_URI -> {
                val uri = intent.getParcelableExtraCompat<Uri>(INTENT_VIEW_URI)
                val mimeType = intent.getStringExtra(INTENT_VIEW_MIME)
                openInternalContentUri(uri, mimeType)
                null
            }
            "org.projectnox.nox.RUN_OCR_BENCHMARK" -> {
                val corpusDir = intent.getStringExtra("corpus_dir")
                val authenticDir = intent.getStringExtra("authentic_dir")
                val outDir = intent.getStringExtra("out_dir")
                val transBenchJson = intent.getStringExtra("trans_bench_json")
                val strictOfflineOnly = intent.getBooleanExtra("strict_offline_only", false)
                val skipOcr = intent.getBooleanExtra("skip_ocr", false)
                val runTransBench = intent.getBooleanExtra("run_translation_bench", true)
                val exportCovers = intent.getBooleanExtra("export_discord_covers", true)
                val runMemoryStress = intent.getBooleanExtra("run_memory_stress", false)
                val runOcrSpaceCheck = intent.getBooleanExtra("run_ocr_space_check", false)
                val runE2eDownloadAutoTranslate = intent.getBooleanExtra("run_e2e_download_autotranslate", false)
                val openReaderOnE2e = intent.getBooleanExtra("open_reader_on_e2e", false)
                val cleanupE2eAutoTranslate = intent.getBooleanExtra("cleanup_e2e_autotranslate", false)
                lifecycleScope.launchIO {
                    if (!skipOcr) {
                        runCatching {
                            eu.kanade.translation.benchmark.OcrCorpusBenchmarkRunner.runCorpus(
                                context = applicationContext,
                                corpusDirPath = corpusDir,
                                outDirPath = outDir,
                            )
                        }.onFailure { err ->
                            logcat(LogPriority.ERROR, err) { "[NoxOcrBench] Benchmark failed" }
                        }
                    }
                    if (!authenticDir.isNullOrBlank()) {
                        runCatching {
                            eu.kanade.translation.benchmark.OcrCorpusBenchmarkRunner.runCorpus(
                                context = applicationContext,
                                corpusDirPath = authenticDir,
                                outDirPath = outDir,
                            )
                        }.onFailure { err ->
                            logcat(LogPriority.ERROR, err) { "[NoxOcrBench] Authentic benchmark failed" }
                        }
                    }
                    if (runMemoryStress) {
                        runCatching {
                            eu.kanade.translation.benchmark.OcrCorpusBenchmarkRunner.runProlongedMemoryStressTest(
                                context = applicationContext,
                                corpusDirPath = corpusDir,
                                authenticDirPath = authenticDir,
                                outDirPath = outDir,
                            )
                        }.onFailure { err ->
                            logcat(LogPriority.ERROR, err) { "[NoxOcrBench] Memory stress test failed" }
                        }
                    }
                    if (runOcrSpaceCheck) {
                        runCatching {
                            eu.kanade.translation.benchmark.OcrCorpusBenchmarkRunner.runLiveOcrSpaceCheck(
                                context = applicationContext,
                                sampleImagePath = null,
                                outDirPath = outDir,
                            )
                        }.onFailure { err ->
                            logcat(LogPriority.ERROR, err) { "[NoxOcrBench] Live OCR.space check failed" }
                        }
                    }
                    if (runTransBench) {
                        runCatching {
                            eu.kanade.translation.benchmark.OcrCorpusBenchmarkRunner.runTranslationBenchmark(
                                context = applicationContext,
                                benchJsonPath = transBenchJson,
                                outDirPath = outDir,
                                strictOfflineOnly = strictOfflineOnly,
                            )
                        }.onFailure { err ->
                            logcat(LogPriority.ERROR, err) { "[NoxTransBench] Translation benchmark failed" }
                        }
                    }
                    if (exportCovers) {
                        runCatching {
                            eu.kanade.translation.benchmark.OcrCorpusBenchmarkRunner.exportDiscordCoverSamples(
                                outDirPath = outDir,
                                context = applicationContext,
                            )
                        }.onFailure { err ->
                            logcat(LogPriority.ERROR, err) { "[NoxOcrBench] Discord cover export failed" }
                        }
                    }
                    if (runE2eDownloadAutoTranslate) {
                        runCatching {
                            eu.kanade.translation.benchmark.E2eDownloadAutoTranslateHarness.run(
                                context = applicationContext,
                                outDirPath = outDir,
                                openReader = openReaderOnE2e,
                            )
                        }.onFailure { err ->
                            logcat(LogPriority.ERROR, err) { "[NoxE2eHarness] E2E test failed" }
                        }
                    }
                    if (cleanupE2eAutoTranslate) {
                        runCatching {
                            eu.kanade.translation.benchmark.E2eDownloadAutoTranslateHarness.cleanup(applicationContext)
                        }
                    }
                }
                null
            }
            "org.projectnox.nox.RUN_ADENDO08_E2E" -> {
                val phase = intent.getStringExtra("phase") ?: "t01_off"
                val outDir = intent.getStringExtra("out_dir")
                lifecycleScope.launchIO {
                    runCatching {
                        eu.kanade.translation.benchmark.Adendo08DeviceE2eHarness.runPhase(
                            context = applicationContext,
                            phase = phase,
                            outDirPath = outDir,
                        )
                    }.onFailure { err ->
                        logcat(LogPriority.ERROR, err) { "[NoxAd8E2e] Phase $phase failed" }
                    }
                }
                null
            }
            "org.projectnox.nox.RUN_EXT_PARITY" -> {
                val mode = intent.getStringExtra("mode") ?: "trust_and_audit"
                val outDir = intent.getStringExtra("out_dir")
                lifecycleScope.launchIO {
                    runCatching {
                        eu.kanade.translation.benchmark.ExtensionParityDeviceHarness.runMode(
                            context = applicationContext,
                            mode = mode,
                            outDirPath = outDir,
                        )
                    }.onFailure { err ->
                        logcat(LogPriority.ERROR, err) { "[NoxExtParity] Mode $mode failed" }
                    }
                }
                null
            }
            "org.projectnox.nox.RUN_CHAPTER_SPEED_BENCHMARK" -> {
                val corpusDir = intent.getStringExtra("corpus_dir")
                val authenticDir = intent.getStringExtra("authentic_dir")
                val outDir = intent.getStringExtra("out_dir")
                val outFile = intent.getStringExtra("out_file") ?: "chapter_speed_benchmark.json"
                lifecycleScope.launchIO {
                    runCatching {
                        eu.kanade.translation.benchmark.ChapterSpeedBenchmarkRunner.run(
                            context = applicationContext,
                            corpusDirPath = corpusDir,
                            authenticDirPath = authenticDir,
                            outDirPath = outDir,
                            outFileName = outFile,
                        )
                    }.onFailure { err ->
                        logcat(LogPriority.ERROR, err) { "[NoxSpeedBench] Benchmark failed" }
                    }
                }
                null
            }
            "org.projectnox.nox.RUN_NOVEL_TRANSLATION_BENCHMARK" -> {
                val corpusDir = intent.getStringExtra("corpus_dir")
                val outDir = intent.getStringExtra("out_dir")
                val mode = intent.getStringExtra("mode") ?: "online"
                lifecycleScope.launchIO {
                    runCatching {
                        eu.kanade.tachiyomi.extension.novel.translation.NovelTranslationBenchmarkRunner.run(
                            context = applicationContext,
                            corpusDirPath = corpusDir,
                            outDirPath = outDir,
                            mode = mode,
                        )
                    }.onFailure { err ->
                        logcat(LogPriority.ERROR, err) { "[NoxNovelBench] Benchmark failed" }
                    }
                }
                null
            }
            "org.projectnox.nox.RUN_GOOGLE_E2E_VALIDATION" -> {
                val mode = intent.getStringExtra("mode") ?: "5chapters"
                val outDir = intent.getStringExtra("out_dir")
                val openUi = intent.getBooleanExtra("open_ui", false)
                lifecycleScope.launchIO {
                    runCatching {
                        if (mode == "cleanup") {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                navigator.popUntilRoot()
                            }
                        }
                        val targetMangaId = eu.kanade.translation.benchmark.GoogleTranslateE2eHarness.run(
                            context = applicationContext,
                            mode = mode,
                            outDirPath = outDir,
                            openUi = openUi,
                        )
                        if (targetMangaId != null && openUi) {
                            kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                                if (mode == "novel_e2e") {
                                    val chId =
                                        eu.kanade.translation.benchmark.GoogleTranslateE2eHarness
                                            .lastLaunchedNovelChapterId ?: -1L
                                    startActivity(
                                        Intent(
                                            applicationContext,
                                            eu.kanade.tachiyomi.ui.reader.NovelReaderActivity::class.java,
                                        ).apply {
                                            putExtra("manga_id", targetMangaId)
                                            putExtra("chapter_id", chId)
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                        },
                                    )
                                } else {
                                    navigator.popUntilRoot()
                                    navigator.push(MangaScreen(targetMangaId))
                                }
                            }
                        }
                    }.onFailure { err ->
                        logcat(LogPriority.ERROR, err) { "[NoxGoogleE2E] Harness failed" }
                    }
                }
                null
            }
            Intent.ACTION_APPLICATION_PREFERENCES -> {
                navigator.popUntilRoot()
                navigator.push(SettingsScreen())
                null
            }
            Intent.ACTION_SEARCH, Intent.ACTION_SEND, "com.google.android.gms.actions.SEARCH_ACTION" -> {
                // If the intent match the "standard" Android search intent
                // or the Google-specific search intent (triggered by saying or typing "search *query* on *Tachiyomi*" in Google Search/Google Assistant)

                // Get the search query provided in extras, and if not null, perform a global search with it.
                val query = intent.getStringExtra(SearchManager.QUERY) ?: intent.getStringExtra(Intent.EXTRA_TEXT)
                if (!query.isNullOrEmpty()) {
                    navigator.popUntilRoot()
                    navigator.push(DeepLinkScreen(query))
                }
                null
            }
            INTENT_SEARCH -> {
                val query = intent.getStringExtra(INTENT_SEARCH_QUERY)
                if (!query.isNullOrEmpty()) {
                    val filter = intent.getStringExtra(INTENT_SEARCH_FILTER)
                    navigator.popUntilRoot()
                    navigator.push(GlobalSearchScreen(query, filter))
                }
                null
            }
            Intent.ACTION_VIEW -> {
                // Handling opening of backup files
                if (intent.data.toString().endsWith(".tachibk")) {
                    navigator.popUntilRoot()
                    navigator.push(RestoreBackupScreen(intent.data.toString()))
                }
                // Deep link to add extension store
                else if (intent.isAddExtensionStoreIntent()) {
                    intent.data?.getQueryParameter("url")?.let { repoUrl ->
                        navigator.popUntilRoot()
                        navigator.push(ExtensionStoresScreen(repoUrl))
                    }
                } else if (intent.data?.scheme == "nox" && intent.data?.host == "openrouter-callback") {
                    val rawUri = intent.data?.toString()
                    lifecycleScope.launchIO {
                        val transPrefs = uy.kohesive.injekt.Injekt.get<tachiyomi.domain.translation.TranslationPreferences>()
                        val res = eu.kanade.translation.api.OpenRouterOAuthManager.handleCallbackAndConnect(
                            rawUri = rawUri,
                            preferences = transPrefs,
                        )
                        kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.Main) {
                            if (res.isSuccess) {
                                toast("OpenRouter conectado com sucesso.")
                            } else {
                                toast(res.exceptionOrNull()?.message ?: "Falha ao conectar OpenRouter.")
                            }
                        }
                    }
                } else if (intent.data?.scheme == "nox-discord") {
                    val session = eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.pendingSession
                    val code = eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.extractCallbackCode(
                        uri = intent.data,
                        expectedState = session?.state,
                    )
                    if (session != null && code != null) {
                        val discordPrefs = uy.kohesive.injekt.Injekt.get<tachiyomi.domain.discord.DiscordPreferences>()
                        val appId = eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.resolveApplicationId(
                            configuredOverride = discordPrefs.applicationId().get(),
                        )
                        if (appId.isNotEmpty()) {
                            lifecycleScope.launchIO {
                                val token = eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.exchangeCodeForToken(
                                    applicationId = appId,
                                    code = code,
                                    codeVerifier = session.codeVerifier,
                                )
                                if (!token.isNullOrBlank()) {
                                    discordPrefs.oauthAccessToken().set(
                                        eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.encryptToken(token),
                                    )
                                    eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.fetchCurrentUser(
                                        token,
                                    )?.let { user ->
                                        discordPrefs.discordUsername().set(user.username)
                                        discordPrefs.discordAvatarUrl().set(user.avatarUrl.orEmpty())
                                    }
                                }
                                eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.pendingSession = null
                            }
                        } else {
                            eu.kanade.tachiyomi.data.discord.DiscordOAuthClient.pendingSession = null
                        }
                    }
                }
                null
            }
            else -> return false
        }

        if (tabToOpen != null) {
            lifecycleScope.launch { HomeScreen.openTab(tabToOpen) }
        }

        ready = true
        return true
    }

    private fun Intent.isAddExtensionStoreIntent(): Boolean {
        return (scheme == "tachiyomi" && data?.host == "add-repo") ||
            (scheme == "nox" && data?.host == "extension-store") ||
            (scheme == "mihon" && data?.host == "extension-store")
    }

    override fun onResume() {
        super.onResume()
        try {
            // Injekt.get<animiru.feature.mpvfiles.MpvConfig>().copyFiles() // Otimização: Movido para carregar apenas no Player
        } catch (_: Throwable) {}
    }

    private fun openInternalContentUri(uri: Uri?, mimeType: String?) {
        if (!isAllowedInternalContentUri(uri?.scheme, uri?.authority, applicationContext.packageName)) {
            return
        }
        val viewIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, mimeType ?: "*/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        runCatching {
            startActivity(Intent.createChooser(viewIntent, null))
        }.onFailure { err ->
            toast(err.message)
            logcat(LogPriority.ERROR, err) { "Failed to open notification URI" }
        }
    }

    companion object {
        const val INTENT_SEARCH = "eu.kanade.tachiyomi.SEARCH"
        const val INTENT_SEARCH_QUERY = "query"
        const val INTENT_SEARCH_FILTER = "filter"
        const val ACTION_OPEN_TRANSLATION_QUEUE = "org.projectnox.nox.ACTION_OPEN_TRANSLATION_QUEUE"
        const val INTENT_OPEN_URL = "eu.kanade.tachiyomi.OPEN_URL"
        const val INTENT_OPEN_URL_VALUE = "url"
        const val INTENT_OPEN_ERROR_LOG = "eu.kanade.tachiyomi.OPEN_ERROR_LOG"
        const val INTENT_ERROR_LOG_URI = "error_log_uri"
        const val INTENT_OPEN_VIEW_URI = "eu.kanade.tachiyomi.OPEN_VIEW_URI"
        const val INTENT_VIEW_URI = "view_uri"
        const val INTENT_VIEW_MIME = "view_mime"

        internal fun isSafeHttpUrl(rawUrl: String?): Boolean {
            if (rawUrl.isNullOrBlank()) return false
            val scheme = rawUrl.substringBefore(':', "").lowercase()
            return (scheme == "http" || scheme == "https") && rawUrl.contains("://")
        }

        internal fun isAllowedInternalContentUri(
            scheme: String?,
            authority: String?,
            packageName: String,
        ): Boolean {
            return scheme == "content" && authority == "$packageName.provider"
        }
    }
}

// Splash screen: never hold an artificial minimum delay; dismiss quickly once first frame is ready (adapted from Yomotsu v0.24.0, Apache-2.0).
private const val SPLASH_MIN_DURATION = 0 // ms
private const val SPLASH_MAX_DURATION = 350 // ms
private const val SPLASH_EXIT_ANIM_DURATION = 220L // ms

internal fun shouldPromptInitialOnlineConsent(
    onboardingShown: Boolean,
    isOnOnboardingScreen: Boolean,
    isConsentGranted: Boolean,
    isConsentExplicitlySet: Boolean,
    wasPrompted: Boolean,
    strictOffline: Boolean,
    isEngineLocalOffline: Boolean,
): Boolean = onboardingShown &&
    !isOnOnboardingScreen &&
    !isConsentGranted &&
    !isConsentExplicitlySet &&
    !wasPrompted &&
    !strictOffline &&
    !isEngineLocalOffline

internal fun shouldPromptInitialLocalModels(
    onboardingShown: Boolean,
    isOnOnboardingScreen: Boolean,
    onlineConsentFinished: Boolean,
    localModelsPrompted: Boolean,
    essentialModelsInstalled: Boolean,
): Boolean = onboardingShown &&
    !isOnOnboardingScreen &&
    onlineConsentFinished &&
    !localModelsPrompted &&
    !essentialModelsInstalled
