/*
 * Copyright 2024 Abdallah Mehiz
 * https://github.com/abdallahmehiz/mpvKt
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *      http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

/*
 * Code is a mix between PlayerActivity from mpvKt and the former
 * PlayerActivity from Aniyomi.
 */

package eu.kanade.tachiyomi.ui.player

import android.annotation.SuppressLint
import android.app.PictureInPictureParams
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Rect
import android.media.AudioManager
import android.media.session.MediaSession
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.DisplayMetrics
import android.util.Rational
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import android.view.inputmethod.InputMethodManager
import androidx.activity.OnBackPressedCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.net.toUri
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewModelScope
import androidx.media.AudioAttributesCompat
import androidx.media.AudioFocusRequestCompat
import androidx.media.AudioManagerCompat
import animiru.feature.mpvfiles.MpvConfig
import animiru.feature.mpvfiles.MpvConfig.Companion.MPV_DIR
import com.hippo.unifile.UniFile
import eu.kanade.presentation.theme.TachiyomiTheme
import eu.kanade.tachiyomi.animesource.model.ChapterType
import eu.kanade.tachiyomi.animesource.model.Hoster
import eu.kanade.tachiyomi.animesource.model.SerializableHoster.Companion.serialize
import eu.kanade.tachiyomi.animesource.model.Video
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.database.models.episode_number
import eu.kanade.tachiyomi.data.database.models.fillermark
import eu.kanade.tachiyomi.data.database.models.last_second_seen
import eu.kanade.tachiyomi.data.database.models.seen
import eu.kanade.tachiyomi.data.database.models.total_seconds
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.source.online.HttpSource
import eu.kanade.tachiyomi.ui.base.activity.BaseActivity
import eu.kanade.tachiyomi.ui.player.cast.CastScreen
import eu.kanade.tachiyomi.ui.player.controls.PlayerControls
import eu.kanade.tachiyomi.ui.player.settings.AdvancedPlayerPreferences
import eu.kanade.tachiyomi.ui.player.settings.AudioPreferences
import eu.kanade.tachiyomi.ui.player.settings.GesturePreferences
import eu.kanade.tachiyomi.ui.player.settings.PlayerPreferences
import eu.kanade.tachiyomi.ui.player.settings.SubtitlePreferences
import eu.kanade.tachiyomi.ui.player.utils.ChapterUtils.Companion.getStringRes
import eu.kanade.tachiyomi.util.system.powerManager
import eu.kanade.tachiyomi.util.system.toShareIntent
import eu.kanade.tachiyomi.util.system.toast
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import logcat.LogPriority
import tachiyomi.core.common.i18n.stringResource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchNonCancellable
import tachiyomi.core.common.util.lang.launchUI
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.logcat
import tachiyomi.i18n.MR
import tachiyomi.i18n.aniyomi.AYMR
import tachiyomi.i18n.aniyomi.background_updated
import tachiyomi.i18n.aniyomi.mpv_media_title
import tachiyomi.i18n.aniyomi.no_hosters
import tachiyomi.i18n.aniyomi.no_next_episode
import tachiyomi.i18n.aniyomi.share_screenshot_info
import tachiyomi.i18n.aniyomi.thumbnail_updated
import tachiyomi.i18n.cover_updated
import tachiyomi.i18n.notification_cover_update_failed
import tachiyomi.i18n.notification_first_add_to_library
import tachiyomi.i18n.picture_saved
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Calendar
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.time.Duration.Companion.milliseconds
import tachiyomi.i18n.action_close

class PlayerActivity : BaseActivity() {
    private val viewModel by viewModels<PlayerViewModel>()
    private val mpv by lazy { viewModel.mpv }
    private val player by lazy { AniyomiMPVView(this, null) }
    private val playerObserver by lazy { PlayerObserver(this) }
    private val playerErrorDialogState = mutableStateOf<String?>(null)
    private val windowInsetsController by lazy { WindowCompat.getInsetsController(window, window.decorView) }
    private val audioManager by lazy { getSystemService(AUDIO_SERVICE) as AudioManager }
    private val inputMethodManager by lazy { getSystemService(INPUT_METHOD_SERVICE) as InputMethodManager }

    private var mediaSession: MediaSession? = null
    private val gesturePreferences: GesturePreferences = Injekt.get()
    private val playerPreferences: PlayerPreferences = Injekt.get()
    private val audioPreferences: AudioPreferences = Injekt.get()
    private val advancedPlayerPreferences: AdvancedPlayerPreferences = Injekt.get()
    private val subtitlePreferences: SubtitlePreferences = Injekt.get()

    // ANK -->
    private val mpvConfig: MpvConfig = Injekt.get()
    // ANK <--

    // AM (CONNECTIONS) -->
    // <-- AM (CONNECTIONS)

    private var audioFocusRequest: AudioFocusRequestCompat? = null
    private var restoreAudioFocus: () -> Unit = {}

    private val externalPlayerLauncher = registerForActivityResult(
        ActivityResultContracts.StartActivityForResult(),
    ) { result ->
        val data = result.data
        if (data != null) {
            val positionExtra = data.extras?.get("extra_position") ?: data.extras?.get("position")
            val currentPos = when (positionExtra) {
                is Int -> positionExtra.toLong()
                is Long -> positionExtra
                is Float -> positionExtra.toLong()
                is Double -> positionExtra.toLong()
                else -> null
            }
            val durationExtra = data.extras?.get("extra_duration") ?: data.extras?.get("duration")
            val duration = when (durationExtra) {
                is Int -> durationExtra.toLong()
                is Long -> durationExtra
                is Float -> durationExtra.toLong()
                is Double -> durationExtra.toLong()
                else -> null
            }
            if (currentPos != null) {
                viewModel.updateExternalPlayerProgress(currentPos, duration ?: 0L)
            }
        }
        finish()
    }

    private var pipRect: Rect? = null
    val isPipSupportedAndEnabled by lazy {
        packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE) &&
            playerPreferences.enablePip().get()
    }

    private var pipReceiver: BroadcastReceiver? = null

    private val noisyReceiver = object : BroadcastReceiver() {
        var initialized = false
        override fun onReceive(context: Context?, intent: Intent?) {
            if (intent?.action == AudioManager.ACTION_AUDIO_BECOMING_NOISY) {
                viewModel.pause()
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
            }
        }
    }

    companion object {
        fun newIntent(
            context: Context,
            animeId: Long?,
            episodeId: Long?,
            hostList: List<Hoster>? = null,
            hostIndex: Int? = null,
            vidIndex: Int? = null,
            forceInternalPlayer: Boolean = false,
        ): Intent {
            return Intent(context, PlayerActivity::class.java).apply {
                if (animeId != null) putExtra("animeId", animeId)
                if (episodeId != null) putExtra("episodeId", episodeId)
                hostIndex?.let { putExtra("hostIndex", it) }
                vidIndex?.let { putExtra("vidIndex", it) }
                hostList?.let { putExtra("hostList", it.serialize()) }
                putExtra("forceInternalPlayer", forceInternalPlayer)
                addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
        }

        // ANK -->

        /** Upper bound on how long player startup blocks on a pending mpv config copy. */
        private const val MPV_COPY_AWAIT_TIMEOUT_MS = 5_000L
        // ANK <--

        // ANK -->

        /** mpv option names start alphanumeric and hold nothing but these; anything else is not one. */
        private val MPV_OPTION_NAME_REGEX = Regex("^[a-zA-Z0-9][a-zA-Z0-9_-]*$")

        /** A value made up of only these needs none of mpv's escaping mechanisms. */
        private val MPV_PLAIN_OPTION_VALUE_REGEX = Regex("^[a-zA-Z0-9_.:/+-]*$")
        // ANK <--
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)

        val animeId = intent.getLongExtra("animeId", -1L).takeIf { it != -1L }
            ?: intent.getLongExtra("manga", -1L).takeIf { it != -1L }
            ?: intent.extras?.getLong("animeId") ?: -1L
        val episodeId = intent.getLongExtra("episodeId", -1L).takeIf { it != -1L }
            ?: intent.getLongExtra("chapter", -1L).takeIf { it != -1L }
            ?: intent.extras?.getLong("episodeId") ?: -1L
        val hostList = intent.extras?.getString("hostList") ?: ""
        val hostIndex = intent.getIntExtra("hostIndex", -1)
        val vidIndex = intent.getIntExtra("vidIndex", -1)
        if (animeId <= 0L || episodeId <= 0L) {
            logcat(LogPriority.ERROR) {
                "PlayerActivity launched with invalid animeId: $animeId, episodeId: $episodeId"
            }
            playerErrorDialogState.value = "Identificador de anime/episódio inválido ($animeId / $episodeId)"
            return
        }
        NotificationReceiver.dismissNotification(
            this,
            animeId.hashCode(),
            Notifications.ID_NEW_EPISODES,
        )

        viewModel.saveCurrentEpisodeWatchingProgress()

        lifecycleScope.launchNonCancellable {
            viewModel.updateIsLoadingEpisode(true)
            viewModel.updateIsLoadingHosters(true)

            val initResult = viewModel.init(animeId, episodeId, hostList, hostIndex, vidIndex)
            if (!initResult.second.getOrDefault(false)) {
                val exception = initResult.second.exceptionOrNull() ?: IllegalStateException(
                    "Unknown error",
                )
                withUIContext {
                    setInitialEpisodeError(exception)
                }
                viewModel.updateIsLoadingHosters(false)
                return@launchNonCancellable
            }

            viewModel.updateIsLoadingHosters(false)

            val source = viewModel.currentSource.value ?: return@launchNonCancellable
            lifecycleScope.launch {
                viewModel.loadHosters(
                    source = source,
                    hosterList = initResult.first.hosterList ?: emptyList(),
                    hosterIndex = initResult.first.videoIndex.first,
                    videoIndex = initResult.first.videoIndex.second,
                )
            }
        }

        setIntent(intent)
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        registerSecureActivity(this)
        super.onCreate(savedInstanceState)
        viewModel.castManager.initialize(this)

        try {
            setupPlayerMPV()
            mpvConfig.onPlayerCreated()
            setupPlayerAudio()
            setupMediaSession()
            setupPlayerOrientation()
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed during player onCreate setup" }
            playerErrorDialogState.value = "Erro ao carregar o player: ${e.message ?: e.toString()}"
        }

        viewModel.eventFlow
            .onEach { event ->
                when (event) {
                    is PlayerViewModel.Event.SavedImage -> {
                        onSaveImageResult(event.result)
                    }
                    is PlayerViewModel.Event.ShareImage -> {
                        onShareImageResult(event.uri, event.seconds)
                    }
                    is PlayerViewModel.Event.SetCoverResult -> {
                        onSetAsArtResult(event.result, event.artType)
                    }
                    is PlayerViewModel.Event.ShowToast -> {
                        showToast(stringResource(event.stringResource))
                    }
                    is PlayerViewModel.Event.ShowToastString -> {
                        showToast(event.string)
                    }
                    is PlayerViewModel.Event.ChangeEpisode -> {
                        changeEpisode(event.episodeId, event.autoPlay)
                    }
                    is PlayerViewModel.Event.SetVideo -> {
                        setVideo(event.video)
                    }
                    is PlayerViewModel.Event.SetStatusBar -> {
                        if (event.show) {
                            windowInsetsController.show(WindowInsetsCompat.Type.statusBars())
                        } else {
                            windowInsetsController.hide(WindowInsetsCompat.Type.statusBars())
                        }
                    }
                    is PlayerViewModel.Event.SetBrightness -> {
                        window.attributes = window.attributes.apply {
                            screenBrightness = event.brightness
                        }
                    }
                    is PlayerViewModel.Event.ChangeVideoAspect -> {
                        changeVideoAspect(event.aspect)
                    }
                    PlayerViewModel.Event.CycleRotations -> {
                        cycleRotations()
                    }
                    is PlayerViewModel.Event.SetKeyboard -> {
                        if (event.show) {
                            forceShowSoftwareKeyboard()
                        } else {
                            forceHideSoftwareKeyboard()
                        }
                    }
                    PlayerViewModel.Event.ToggleKeyboard -> {
                        toggleShowSoftwareKeyboard()
                    }
                    // ANK -->
                    is PlayerViewModel.Event.SetVideoLoadError -> {
                        setInitialEpisodeError(event.error)
                    }
                    // ANK <--
                }
            }
            .launchIn(lifecycleScope)

        // AM (DISCORD) -->
        viewModel.viewModelScope.launchIO {
            updateDiscordRPC(exitingPlayer = false)
        }
        // <-- AM (DISCORD)

        setContent {
            TachiyomiTheme {
                Box(modifier = Modifier.fillMaxSize()) {
                    AndroidView(
                        factory = { player },
                        modifier = Modifier.onGloballyPositioned {
                            pipRect = run {
                                val boundsInWindow = it.boundsInWindow()
                                Rect(
                                    boundsInWindow.left.toInt(),
                                    boundsInWindow.top.toInt(),
                                    boundsInWindow.right.toInt(),
                                    boundsInWindow.bottom.toInt(),
                                )
                            }
                        },
                    )
                    val isCasting by viewModel.isCasting.collectAsState()
                    if (isCasting) {
                        val castState by viewModel.castState.collectAsState()
                        val castUiData by viewModel.castUiData.collectAsState()
                        val currentAnime by viewModel.currentAnime.collectAsState()
                        val currentEpisode by viewModel.currentEpisode.collectAsState()
                        val hasPreviousEpisode by viewModel.hasPreviousEpisode.collectAsState()
                        val hasNextEpisode by viewModel.hasNextEpisode.collectAsState()

                        CastScreen(
                            anime = currentAnime,
                            episode = currentEpisode,
                            castState = castState,
                            castUiData = castUiData,
                            hasPrevious = hasPreviousEpisode,
                            hasNext = hasNextEpisode,
                            onBack = {
                                viewModel.castManager.disconnect()
                                finish()
                            },
                            onStopCasting = {
                                viewModel.castManager.disconnect()
                            },
                            onSkipIntroClicked = { viewModel.onSkipIntro() },
                            onClickChapter = { },
                            onClickDuration = {
                                viewModel.castUiData.update { it.copy(invertDurationTimer = !it.invertDurationTimer) }
                            },
                            onSeekBarChange = { viewModel.castManager.seekTo(it.toLong()) },
                            onClickPlaylist = { viewModel.showDialog(Dialogs.EpisodeList) },
                            onClickSpeed = { viewModel.showSheet(Sheets.PlaybackSpeed) },
                            onClickSubs = { viewModel.showSheet(Sheets.SubtitleTracks) },
                            onClickAudio = { viewModel.showSheet(Sheets.AudioTracks) },
                            onClickQuality = { viewModel.showSheet(Sheets.QualityTracks) },
                            onCastManagerEvent = { viewModel.castManager.handleCastManagerEvent(it) },
                        )
                    } else {
                        PlayerControls(
                            viewModel = viewModel,
                            onBackPress = {
                                if (isPipSupportedAndEnabled && viewModel.paused == false &&
                                    playerPreferences.pipOnExit().get()
                                ) {
                                    enterPictureInPictureMode(createPipParams())
                                } else {
                                    finish()
                                }
                            },
                        )
                    }

                    val errorDialogMessage by playerErrorDialogState
                    if (errorDialogMessage != null) {
                        AlertDialog(
                            onDismissRequest = {
                                playerErrorDialogState.value = null
                                finish()
                            },
                            title = {
                                Text(text = "Erro no Player")
                            },
                            text = {
                                Text(text = errorDialogMessage ?: "")
                            },
                            confirmButton = {
                                TextButton(
                                    onClick = {
                                        playerErrorDialogState.value = null
                                        finish()
                                    },
                                ) {
                                    Text(text = tachiyomi.presentation.core.i18n.stringResource(MR.strings.action_close))
                                }
                            },
                        )
                    }
                }
            }
        }

        // ANK -->
        // Migrate system back gesture handling to OnBackPressedDispatcher
        onBackPressedDispatcher.addCallback(
            this,
            object : OnBackPressedCallback(true) {
                override fun handleOnBackPressed() = backPressed()
            },
        )
        // ANK <--

        onNewIntent(this.intent)
    }

    override fun onDestroy() {
        player.isExiting = true

        audioFocusRequest?.let {
            AudioManagerCompat.abandonAudioFocusRequest(audioManager, it)
        }
        audioFocusRequest = null

        mediaSession?.let {
            it.isActive = false
            it.release()
        }

        if (noisyReceiver.initialized) {
            unregisterReceiver(noisyReceiver)
            noisyReceiver.initialized = false
        }

        pipReceiver?.let { receiver ->
            runCatching { unregisterReceiver(receiver) }
            pipReceiver = null
        }

        mpv.removeLogObserver(playerObserver)
        mpv.removeObserver(playerObserver)
        // ANK -->
        // `mpv` is owned by the retained PlayerViewModel and must survive activity
        // recreation (e.g. config changes), so it's closed in onCleared() instead of here.
        // mpv.close()
        // ANK <--

        // ANK -->
        mpvConfig.onPlayerDestroyed()
        // ANK <--

        // AM (DISCORD) -->
        updateDiscordRPC(exitingPlayer = true)
        // <-- AM (DISCORD)

        super.onDestroy()
    }

    override fun onPause() {
        viewModel.saveCurrentEpisodeWatchingProgress()

        // AM (DISCORD) -->
        if (isInPictureInPictureMode) {
            updateDiscordRPC(exitingPlayer = false)
            super.onPause()
            return
        }
        updateDiscordRPC(exitingPlayer = true)
        // <-- AM (DISCORD)

        player.isExiting = true
        if (isFinishing) {
            viewModel.deletePendingEpisodes()
            mpv.command("stop")
        } else {
            viewModel.pause()
        }

        super.onPause()
    }

    override fun onStop() {
        window.attributes.screenBrightness.let {
            if (playerPreferences.rememberPlayerBrightness().get() && it != -1f) {
                playerPreferences.playerBrightnessValue().set(it)
            }
        }

        if (isInPictureInPictureMode && powerManager.isInteractive) {
            viewModel.deletePendingEpisodes()
        }

        super.onStop()
    }

    override fun onUserLeaveHint() {
        if (isPipSupportedAndEnabled && viewModel.paused == false && playerPreferences.pipOnExit().get()) {
            enterPictureInPictureMode()
        }
        super.onUserLeaveHint()
    }

    // ANK -->
    private fun backPressed() {
        // ANK <--
        if (isPipSupportedAndEnabled && viewModel.paused == false && playerPreferences.pipOnExit().get()) {
            if (viewModel.sheetShown.value == Sheets.None &&
                viewModel.panelShown.value == Panels.None &&
                viewModel.dialogShown.value == Dialogs.None
            ) {
                enterPictureInPictureMode()
            }
            // ANK -->
            return
        }

        // Default behavior: finish the activity
        finish()
        // ANK <--
    }

    override fun onStart() {
        super.onStart()
        setPictureInPictureParams(createPipParams())
        WindowCompat.setDecorFitsSystemWindows(window, false)
        window.setFlags(
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
        )
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        window.decorView.systemUiVisibility =
            View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY or
            View.SYSTEM_UI_FLAG_LAYOUT_STABLE or
            View.SYSTEM_UI_FLAG_HIDE_NAVIGATION or
            View.SYSTEM_UI_FLAG_LOW_PROFILE
        windowInsetsController.hide(WindowInsetsCompat.Type.systemBars())
        windowInsetsController.hide(WindowInsetsCompat.Type.navigationBars())
        windowInsetsController.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        window.addFlags(WindowManager.LayoutParams.FLAG_DRAWS_SYSTEM_BAR_BACKGROUNDS)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes.layoutInDisplayCutoutMode = if (playerPreferences.playerFullscreen().get()) {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            } else {
                WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_NEVER
            }
        }

        if (playerPreferences.rememberPlayerBrightness().get()) {
            playerPreferences.playerBrightnessValue().get().let {
                if (it != -1f) viewModel.changeBrightnessTo(it)
            }
        }

        // AM (DISCORD) -->
        updateDiscordRPC(exitingPlayer = false)
        // <-- AM (DISCORD)
    }

    private fun UniFile.writeText(text: String) {
        this.openOutputStream().use {
            it.write(text.toByteArray())
        }
    }

    private fun setupPlayerMPV() {
        val mpvDir = UniFile.fromFile(applicationContext.filesDir)?.createDirectory(MPV_DIR)
            ?: run {
                logcat(LogPriority.ERROR) {
                    "Failed to create MPV directory: $MPV_DIR in ${applicationContext.filesDir}"
                }
                return
            }

        val mpvConfFile = mpvDir.findFile("mpv.conf") ?: mpvDir.createFile("mpv.conf")
        mpvConfFile?.writeText(advancedPlayerPreferences.mpvConf().get())
        val mpvInputFile = mpvDir.findFile("input.conf") ?: mpvDir.createFile("input.conf")
        mpvInputFile?.writeText(advancedPlayerPreferences.mpvInput().get())

        // ANK -->
        // mpv reads scripts/, script-opts/ and shaders/ during init, so it must not start while
        // MpvConfig is midway through deleting and rewriting them.
        val copied = runBlocking {
            withTimeoutOrNull(MPV_COPY_AWAIT_TIMEOUT_MS.milliseconds) { mpvConfig.awaitCopy() } != null
        }
        if (!copied) {
            logcat(LogPriority.WARN) { "Timed out waiting for the mpv config copy; initializing anyway" }
        }
        // ANK <--

        player.init(mpv)

        val showBlackBars = if (subtitlePreferences.subtitleBlackBars().get()) "yes" else "no"
        mpv.setOptionString("sub-ass-force-margins", showBlackBars)
        mpv.setOptionString("sub-use-margins", showBlackBars)
        mpv.addLogObserver(playerObserver)
        mpv.addObserver(playerObserver)
    }

    private fun setupPlayerAudio() {
        with(audioPreferences) {
            audioChannels().get().let { mpv.setPropertyString(it.property, it.value) }

            val request = AudioFocusRequestCompat.Builder(AudioManagerCompat.AUDIOFOCUS_GAIN).also {
                it.setAudioAttributes(
                    AudioAttributesCompat.Builder().setUsage(AudioAttributesCompat.USAGE_MEDIA)
                        .setContentType(AudioAttributesCompat.CONTENT_TYPE_MUSIC).build(),
                )
                it.setOnAudioFocusChangeListener(audioFocusChangeListener)
            }.build()
            AudioManagerCompat.requestAudioFocus(audioManager, request).let {
                if (it == AudioManager.AUDIOFOCUS_REQUEST_FAILED) return@let
                audioFocusRequest = request
            }
        }
    }

    private val audioFocusChangeListener = AudioManager.OnAudioFocusChangeListener {
        when (it) {
            AudioManager.AUDIOFOCUS_LOSS,
            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT,
            -> {
                val oldRestore = restoreAudioFocus
                val wasPlayerPaused = viewModel.paused ?: false
                viewModel.pause()
                restoreAudioFocus = {
                    oldRestore()
                    if (!wasPlayerPaused) viewModel.unpause()
                }
            }

            AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK -> {
                mpv.command("multiply", "volume", "0.5")
                restoreAudioFocus = {
                    mpv.command("multiply", "volume", "2")
                }
            }

            AudioManager.AUDIOFOCUS_GAIN -> {
                restoreAudioFocus()
                restoreAudioFocus = {}
            }

            AudioManager.AUDIOFOCUS_REQUEST_FAILED -> {
                logcat(LogPriority.DEBUG) { "didn't get audio focus" }
            }
        }
    }

    override fun onResume() {
        // AM (DISCORD) -->
        updateDiscordRPC(exitingPlayer = false)
        // <-- AM (DISCORD)

        if (!player.isExiting) {
            super.onResume()
            return
        }

        player.isExiting = false
        super.onResume()

        viewModel.currentVolume.update {
            audioManager.getStreamVolume(AudioManager.STREAM_MUSIC).also {
                if (it < viewModel.maxVolume) viewModel.changeMPVVolumeTo(100)
            }
        }
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        if (!isInPictureInPictureMode) {
            viewModel.changeVideoAspect(playerPreferences.aspectState().get())
        } else {
            viewModel.hideControls()
        }
        super.onConfigurationChanged(newConfig)
    }

    fun showToast(message: String) {
        runOnUiThread { toast(message) }
    }

    // A bunch of observers

    @Suppress("unused")
    internal fun onObserverEvent(property: String, value: Long) {
        if (player.isExiting) return
    }

    @Suppress("unused")
    internal fun onObserverEvent(property: String) {
        if (player.isExiting) return
    }

    internal fun onObserverEvent(property: String, value: Boolean) {
        if (player.isExiting) return
        when (property) {
            "pause" if value -> {
                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

                // ANK -->
                updateDiscordRPC(exitingPlayer = false)
                // ANK <--
            }
            "pause" -> {
                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)

                // ANK -->
                updateDiscordRPC(exitingPlayer = false)
                // ANK <--
            }
            "eof-reached" -> endFile(value)
        }
    }

    internal fun onObserverEvent(property: String, value: String) {
        if (player.isExiting) return
        when (property.substringBeforeLast("/")) {
            "user-data/aniyomi" -> viewModel.handleLuaInvocation(property, value)
        }
    }

    @Suppress("unused")
    internal fun onObserverEvent(property: String, value: Double) {
        if (player.isExiting) return
        when (property) {
            "video-params/aspect" -> if (isPipSupportedAndEnabled && isInPictureInPictureMode) {
                setPictureInPictureParams(createPipParams())
            }
        }
    }

    @Suppress("unused")
    internal fun onObserverEvent(property: String, value: MPVNode) {
        if (player.isExiting) return
    }

    internal fun event(eventId: Int, node: MPVNode) {
        if (player.isExiting) return
        when (eventId) {
            MPV.mpvEvent.MPV_EVENT_FILE_LOADED -> {
                viewModel.viewModelScope.launchIO { fileLoaded() }
            }
            MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                player.isExiting = false
                updateDiscordRPC(exitingPlayer = false)
            }
            MPV.mpvEvent.MPV_EVENT_END_FILE -> {
                val errorNode = node.asMap()?.get("file_error") ?: return
                var errorMessage = errorNode.asString() ?: "Error: File ended"

                val httpError = playerObserver.httpError
                if (!httpError.isNullOrEmpty()) {
                    errorMessage += ": $httpError"
                    playerObserver.httpError = null
                }

                logcat(LogPriority.ERROR) { errorMessage }
                showToast(errorMessage)

                viewModel.setCurrentVideoError()

                if (playerPreferences.switchOnFailure().get()) {
                    if (!viewModel.loadBestVideo()) {
                        playerErrorDialogState.value = errorMessage
                    }
                } else {
                    viewModel.setIsStopped(true)
                }
            }
        }
    }

    fun createPipParams(): PictureInPictureParams {
        val builder = PictureInPictureParams.Builder()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val anime = viewModel.currentAnime.value
            val episode = viewModel.currentEpisode.value

            if (anime != null && episode != null) {
                builder.setTitle(anime.title).setSubtitle(episode.name)
            }
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val autoEnter = playerPreferences.pipOnExit().get()
            builder.setAutoEnterEnabled(viewModel.paused == false && autoEnter)
            builder.setSeamlessResizeEnabled(viewModel.paused == false && autoEnter)
        }
        builder.setActions(
            createPipActions(
                context = this,
                isPaused = viewModel.paused ?: true,
                replaceWithPrevious = playerPreferences.pipReplaceWithPrevious().get(),
                playlistCount = viewModel.currentPlaylist.value.size,
                playlistPosition = viewModel.getCurrentEpisodeIndex(),
            ),
        )
        builder.setSourceRectHint(pipRect)
        mpv.getPropertyInt("video-params/h")?.let { height ->
            val aspect = player.getVideoOutAspect() ?: return@let
            val width = height * aspect
            if (width > 0 && height > 0) {
                val rational = Rational(height, width.toInt()).toFloat()
                if (rational in 0.42..2.38) builder.setAspectRatio(Rational(width.toInt(), height))
            }
        }
        return builder.build()
    }

    @SuppressLint("UnspecifiedRegisterReceiverFlag")
    override fun onPictureInPictureModeChanged(isInPictureInPictureMode: Boolean, newConfig: Configuration) {
        pipReceiver?.let { receiver ->
            runCatching { unregisterReceiver(receiver) }
            pipReceiver = null
        }
        if (isInPictureInPictureMode) {
            setPictureInPictureParams(createPipParams())
            viewModel.hideControls()
            viewModel.hideSeekBar()
            viewModel.isBrightnessSliderShown.update { false }
            viewModel.isVolumeSliderShown.update { false }
            viewModel.sheetShown.update { Sheets.None }
            pipReceiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context?, intent: Intent?) {
                    if (intent == null || intent.action != PIP_INTENTS_FILTER) return
                    when (intent.getIntExtra(PIP_INTENT_ACTION, 0)) {
                        PIP_PAUSE -> viewModel.pause()
                        PIP_PLAY -> viewModel.unpause()
                        PIP_NEXT -> viewModel.changeEpisode(false)
                        PIP_PREVIOUS -> viewModel.changeEpisode(true)
                        PIP_SKIP -> viewModel.seekBy(10)
                    }
                    setPictureInPictureParams(createPipParams())
                }
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(pipReceiver, IntentFilter(PIP_INTENTS_FILTER), RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(pipReceiver, IntentFilter(PIP_INTENTS_FILTER))
            }
        }

        super.onPictureInPictureModeChanged(isInPictureInPictureMode, newConfig)
    }

    private fun setupPlayerOrientation() {
        if (player.isExiting) return
        requestedOrientation = when (playerPreferences.defaultPlayerOrientationType().get()) {
            PlayerOrientation.Free -> ActivityInfo.SCREEN_ORIENTATION_SENSOR
            PlayerOrientation.Video -> if ((player.getVideoOutAspect() ?: 0.0) > 1.0) {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            } else {
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }

            PlayerOrientation.Portrait -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
            PlayerOrientation.ReversePortrait -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
            PlayerOrientation.SensorPortrait -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            PlayerOrientation.Landscape -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
            PlayerOrientation.ReverseLandscape -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
            PlayerOrientation.SensorLandscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        }
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent?): Boolean {
        when (keyCode) {
            KeyEvent.KEYCODE_VOLUME_UP -> {
                viewModel.changeVolumeBy(1)
                viewModel.displayVolumeSlider()
            }
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                viewModel.changeVolumeBy(-1)
                viewModel.displayVolumeSlider()
            }
            KeyEvent.KEYCODE_DPAD_LEFT -> viewModel.handleLeftDoubleTap()
            KeyEvent.KEYCODE_DPAD_RIGHT -> viewModel.handleRightDoubleTap()
            KeyEvent.KEYCODE_SPACE -> viewModel.pauseUnpause()
            KeyEvent.KEYCODE_MEDIA_STOP -> finishAndRemoveTask()

            KeyEvent.KEYCODE_MEDIA_REWIND -> viewModel.handleLeftDoubleTap()
            KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> viewModel.handleRightDoubleTap()

            // other keys should be bound by the user in input.conf ig
            else -> {
                event?.let { player.onKey(it) }
                super.onKeyDown(keyCode, event)
            }
        }
        return true
    }

    override fun onKeyUp(keyCode: Int, event: KeyEvent?): Boolean {
        if (event != null && player.onKey(event)) return true
        return super.onKeyUp(keyCode, event)
    }

    private fun setupMediaSession() {
        val previousAction = gesturePreferences.mediaPreviousGesture().get()
        val playAction = gesturePreferences.mediaPlayPauseGesture().get()
        val nextAction = gesturePreferences.mediaNextGesture().get()

        mediaSession = MediaSession(this, "PlayerActivity").apply {
            setCallback(
                object : MediaSession.Callback() {
                    override fun onPlay() {
                        when (playAction) {
                            SingleActionGesture.None -> {}
                            SingleActionGesture.Seek -> {}
                            SingleActionGesture.PlayPause -> {
                                super.onPlay()
                                viewModel.unpause()
                                window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            }
                            SingleActionGesture.Custom -> {
                                mpv.command("keypress", CustomKeyCodes.MediaPlay.keyCode)
                            }

                            SingleActionGesture.Switch -> {}
                        }
                    }

                    override fun onPause() {
                        when (playAction) {
                            SingleActionGesture.None -> {}
                            SingleActionGesture.Seek -> {}
                            SingleActionGesture.PlayPause -> {
                                super.onPause()
                                viewModel.pause()
                                window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                            }
                            SingleActionGesture.Custom -> {
                                mpv.command("keypress", CustomKeyCodes.MediaPlay.keyCode)
                            }

                            SingleActionGesture.Switch -> {}
                        }
                    }

                    override fun onSkipToPrevious() {
                        when (previousAction) {
                            SingleActionGesture.None -> {}
                            SingleActionGesture.Seek -> {
                                viewModel.leftSeek()
                            }
                            SingleActionGesture.PlayPause -> {
                                viewModel.pauseUnpause()
                            }
                            SingleActionGesture.Custom -> {
                                mpv.command("keypress", CustomKeyCodes.MediaPrevious.keyCode)
                            }

                            SingleActionGesture.Switch -> viewModel.changeEpisode(true)
                        }
                    }

                    override fun onSkipToNext() {
                        when (nextAction) {
                            SingleActionGesture.None -> {}
                            SingleActionGesture.Seek -> {
                                viewModel.rightSeek()
                            }
                            SingleActionGesture.PlayPause -> {
                                viewModel.pauseUnpause()
                            }
                            SingleActionGesture.Custom -> {
                                mpv.command("keypress", CustomKeyCodes.MediaNext.keyCode)
                            }

                            SingleActionGesture.Switch -> viewModel.changeEpisode(false)
                        }
                    }

                    override fun onStop() {
                        super.onStop()
                        isActive = false
                        viewModel.pause()
                        window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                        finish()
                    }
                },
            )
            setPlaybackState(
                PlaybackState.Builder()
                    .setActions(
                        PlaybackState.ACTION_PLAY or
                            PlaybackState.ACTION_PAUSE or
                            PlaybackState.ACTION_STOP or
                            PlaybackState.ACTION_SKIP_TO_PREVIOUS or
                            PlaybackState.ACTION_SKIP_TO_NEXT,
                    )
                    .build(),
            )
            isActive = true
        }

        val filter = IntentFilter().apply { addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY) }
        registerReceiver(noisyReceiver, filter)
        noisyReceiver.initialized = true
    }

    // ==== END MPVKT ====

    override fun onSaveInstanceState(outState: Bundle) {
        if (!isChangingConfigurations) {
            viewModel.onSaveInstanceStateNonConfigurationChange()
        }
        super.onSaveInstanceState(outState)
    }

    /**
     * Switches to the episode based on [episodeId],
     * @param episodeId id of the episode to switch the player to
     * @param autoPlay whether the episode is switching due to auto play
     */
    internal fun changeEpisode(episodeId: Long?, autoPlay: Boolean = false) {
        viewModel.sheetShown.update { _ -> Sheets.None }
        viewModel.panelShown.update { _ -> Panels.None }
        viewModel.pause()
        viewModel.clearTracks()
        viewModel.isLoading.update { _ -> true }
        viewModel.resetHosterState()

        lifecycleScope.launch {
            viewModel.updateIsLoadingEpisode(true)
            viewModel.updateIsLoadingHosters(true)
            viewModel.cancelHosterVideoLinksJob()

            val pipEpisodeToasts = playerPreferences.pipEpisodeToasts().get()
            val switchMethod = viewModel.loadEpisode(episodeId)

            viewModel.updateIsLoadingHosters(false)

            when (switchMethod) {
                null -> {
                    if (viewModel.currentAnime.value != null && !autoPlay) {
                        launchUI { toast(AYMR.strings.no_next_episode) }
                    }
                    viewModel.isLoading.update { _ -> false }
                }

                else -> {
                    if (switchMethod.hosterList != null) {
                        when {
                            switchMethod.hosterList.isEmpty() -> setInitialEpisodeError(
                                PlayerViewModel.ExceptionWithStringResource(
                                    "Hoster list is empty",
                                    AYMR.strings.no_hosters,
                                ),
                            )
                            else -> {
                                viewModel.loadHosters(
                                    source = switchMethod.source,
                                    hosterList = switchMethod.hosterList,
                                    hosterIndex = -1,
                                    videoIndex = -1,
                                )
                            }
                        }
                    } else {
                        logcat(LogPriority.ERROR) { "Error getting links" }
                    }

                    if (isInPictureInPictureMode && pipEpisodeToasts) {
                        launchUI { toast(switchMethod.episodeTitle) }
                    }
                }
            }
        }

        viewModel.updateHasPreviousEpisode(
            viewModel.getCurrentEpisodeIndex() != 0,
        )
        viewModel.updateHasNextEpisode(
            viewModel.getCurrentEpisodeIndex() != viewModel.currentPlaylist.value.size - 1,
        )
    }

    fun setVideo(video: Video?, position: Long? = null) {
        if (player.isExiting) return
        if (video == null) return

        if (viewModel.isCasting.value) {
            viewModel.pause()
            val startPos = position
                ?: if (viewModel.isLoadingEpisode.value) {
                    viewModel.currentEpisode.value?.let { episode ->
                        val preservePos = playerPreferences.preserveWatchingPosition().get()
                        if (episode.seen && !preservePos) 0L else (episode.last_second_seen / 1000L)
                    } ?: 0L
                } else {
                    viewModel.castState.value.position
                }
            viewModel.startCasting(startPosition = startPos)
            return
        }

        val forceInternal = intent?.getBooleanExtra("forceInternalPlayer", false) == true
        val alwaysUseExt = playerPreferences.alwaysUseExternalPlayer().get()
        if (!forceInternal && alwaysUseExt) {
            openInExternalPlayer(video, position)
            return
        }

        loadInternalVideo(video, position)
    }

    private fun loadInternalVideo(video: Video, position: Long? = null) {
        try {
            viewModel.setIsStopped(false)
            setHttpOptions(video)

            if (viewModel.isLoadingEpisode.value) {
                viewModel.currentEpisode.value?.let { episode ->
                    val preservePos = playerPreferences.preserveWatchingPosition().get()
                    val resumePosition = position
                        ?: if (episode.seen && !preservePos) {
                            0L
                        } else {
                            episode.last_second_seen
                        }
                    mpv.command("set", "start", "${resumePosition / 1000F}")
                }
            } else {
                viewModel.pos?.let {
                    mpv.command("set", "start", "$it")
                }
            }

            val parsedUrl = parseVideoUrl(video.videoUrl)
            if (parsedUrl.isNullOrEmpty()) {
                throw IllegalStateException("URL do vídeo está vazia")
            }
            loadFile(parsedUrl, video.mpvArgs)

            // AM (DISCORD) -->
            updateDiscordRPC(exitingPlayer = false)
            // <-- AM (DISCORD)
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e) { "Failed to set video" }
            playerErrorDialogState.value = e.message ?: e.toString()
        }
    }

    private fun openInExternalPlayer(video: Video, position: Long? = null) {
        val videoUrl = video.videoUrl
        if (videoUrl.isBlank()) {
            showToast("URL do vídeo está vazia")
            finish()
            return
        }

        val videoUri = videoUrl.toUri()
        val extIntent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(videoUri, "video/*")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)

            val animeTitle = viewModel.anime?.title.orEmpty()
            val epName = viewModel.currentEpisode.value?.name.orEmpty()
            val fullTitle = if (animeTitle.isNotBlank() && epName.isNotBlank()) {
                "$animeTitle - $epName"
            } else {
                animeTitle.ifBlank { epName }
            }
            putExtra("title", fullTitle)

            val headers = video.headers
            if (headers != null && headers.size > 0) {
                val headersArray = Array(headers.size * 2) { i ->
                    if (i % 2 == 0) headers.name(i / 2) else headers.value(i / 2)
                }
                putExtra("headers", headersArray)

                val headerBundle = Bundle()
                for (i in 0 until headers.size) {
                    headerBundle.putString(headers.name(i), headers.value(i))
                }
                putExtra("android.media.intent.extra.HTTP_HEADERS", headerBundle)
                putExtra("extra_headers", headerBundle)
            }

            val subtitles = video.subtitleTracks
            if (subtitles.isNotEmpty()) {
                putExtra("subs", subtitles.map { it.url.toUri() }.toTypedArray())
                putExtra("subs.name", subtitles.map { it.lang }.toTypedArray())
                subtitles.firstOrNull()?.let {
                    putExtra("subs.enable", arrayOf(it.url.toUri()))
                    putExtra("subtitles_location", it.url)
                }
            }

            val resumePos = position ?: viewModel.currentEpisode.value?.let { ep ->
                val preservePos = playerPreferences.preserveWatchingPosition().get()
                if (ep.seen && !preservePos) 0L else ep.last_second_seen
            } ?: 0L
            if (resumePos > 0) {
                putExtra("position", resumePos.toInt())
                putExtra("extra_position", resumePos)
                putExtra("return_result", true)
            }
        }

        val pkgName = playerPreferences.externalPlayerPreference().get().trim()
        var launched = false

        if (pkgName.isNotBlank()) {
            try {
                val targetedIntent = Intent(extIntent).setPackage(pkgName)
                externalPlayerLauncher.launch(targetedIntent)
                launched = true
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Failed to launch external player ($pkgName), falling back to chooser" }
            }
        }

        if (!launched) {
            try {
                val chooser = Intent.createChooser(extIntent, "Abrir com...")
                externalPlayerLauncher.launch(chooser)
                launched = true
            } catch (e: Throwable) {
                logcat(LogPriority.ERROR, e) { "Failed to launch external player chooser" }
            }
        }

        if (!launched) {
            showToast("Player externo não encontrado, abrindo no MPV...")
            loadInternalVideo(video, position)
        }
    }

    // ANK -->

    /**
     * Issues a `loadfile` for [url], appending the per-file options that have to apply no matter
     * which branch started the load. Keeping this in one place is what stops the torrent path from
     * inheriting the previous file's `sid`/`aid`.
     */
    private fun loadFile(url: String, mpvArgs: List<Pair<String, String>> = emptyList()) {
        // We handle selecting these in the viewmodel
        val forcedOptions = listOf(
            Pair("sid", "no"),
            Pair("aid", "no"),
        )

        mpv.command(
            "loadfile",
            url,
            "replace",
            "0",
            formatMpvOptions(mpvArgs + forcedOptions),
        )
    }

    /**
     * Formats [options] for the `options` argument of `loadfile`.
     *
     * mpv parses that argument as its own `key=value` list and never hands it to a shell, so the
     * FFmpeg sanitizers must not be reused here: they reject values mpv accepts (`$`, `(`, `\`, or
     * anything starting with `-`) and they *throw*, which would tear down the event collector that
     * calls [setVideo] -- or crash the app outright from [torrentLinkHandler]'s coroutine.
     *
     * Any value the list syntax itself would otherwise eat -- one holding a `,`, a quote, or
     * whitespace -- is emitted with mpv's `%<bytes>%<value>` escaping. Quoting cannot do the job:
     * mpv's quoted form ends at the first `"` and has no escape for a literal one, so a value
     * containing a quote used to produce an unparsable list and lose every option in it. Option
     * names are validated rather than escaped, since a name mpv could not accept is a mistake in
     * the extension either way.
     */
    private fun formatMpvOptions(options: List<Pair<String, String>>): String {
        val (valid, invalid) = options.partition { (option, _) -> MPV_OPTION_NAME_REGEX.matches(option) }

        invalid.forEach { (option, _) ->
            logcat(LogPriority.WARN) { "Ignoring mpv option with unusable name: $option" }
        }

        return valid.joinToString(",") { (option, value) ->
            if (MPV_PLAIN_OPTION_VALUE_REGEX.matches(value)) {
                "$option=$value"
            } else {
                "$option=%${value.toByteArray().size}%$value"
            }
        }
    }
    // ANK <--

    private fun setInitialEpisodeError(error: Throwable) {
        val msg = if (error is PlayerViewModel.ExceptionWithStringResource) {
            try {
                stringResource(error.stringResource)
            } catch (_: Throwable) {
                error.message ?: "Erro desconhecido"
            }
        } else {
            error.message ?: error.toString()
        }
        logcat(LogPriority.ERROR, error) { "Player initial episode error: $msg" }
        playerErrorDialogState.value = msg
    }

    private fun parseVideoUrl(videoUrl: String?): String? {
        return videoUrl?.toUri()?.resolveUri(this)
            ?: videoUrl
    }

    private fun setHttpOptions(video: Video) {
        if (viewModel.isEpisodeOnline() != true) return
        val source = viewModel.currentSource.value
        val sourceHeaders = when (source) {
            is AnimeHttpSource -> source.headers
            is HttpSource -> source.headers
            else -> null
        }

        val headers = (video.headers ?: sourceHeaders)
            ?.toMultimap()
            ?.entries
            ?.mapNotNull { (rawKey, rawValues) ->
                val cleanKey = rawKey.replace("\r", "").replace("\n", "").trim()
                val cleanVal = (rawValues.firstOrNull() ?: "").replace("\r", "").replace("\n", "").trim()
                if (cleanKey.isNotEmpty()) cleanKey to cleanVal else null
            }
            ?.toMap()
            ?: emptyMap()

        if (headers.isNotEmpty()) {
            val headerNode = MPVNode.ArrayNode(
                headers.map { (key, value) -> MPVNode.StringNode("$key: $value") }.toTypedArray(),
            )
            runCatching {
                mpv.setPropertyNode("http-header-fields", headerNode)
            }.onFailure {
                val httpHeaderString = headers.entries.joinToString(",") { (key, value) ->
                    "$key: ${value.replace(",", "\\,")}"
                }
                mpv.setOptionString("http-header-fields", httpHeaderString)
            }
            (headers["User-Agent"] ?: headers["user-agent"])?.let { mpv.setOptionString("user-agent", it) }
            (headers["Referer"] ?: headers["referer"])?.let { mpv.setOptionString("referrer", it) }
        }
    }

    fun onTrackLoadedFailure(url: String) {
        viewModel.onTrackLoadedFailure(url)
    }

    /**
     * Called from the presenter when a screenshot is ready to be shared. It shows Android's
     * default sharing tool.
     */
    private fun onShareImageResult(uri: Uri, seconds: String) {
        val anime = viewModel.currentAnime.value ?: return
        val episode = viewModel.currentEpisode.value ?: return

        val intent = uri.toShareIntent(
            context = applicationContext,
            message = stringResource(AYMR.strings.share_screenshot_info, anime.title, episode.name, seconds),
        )
        startActivity(intent)
    }

    /**
     * Called from the presenter when a screenshot is saved or fails. It shows a message
     * or logs the event depending on the [result].
     */
    private fun onSaveImageResult(result: PlayerViewModel.SaveImageResult) {
        when (result) {
            is PlayerViewModel.SaveImageResult.Success -> {
                toast(MR.strings.picture_saved)
            }
            is PlayerViewModel.SaveImageResult.Error -> {
                logcat(LogPriority.ERROR, result.error)
            }
        }
    }

    /**
     * Called from the presenter when a screenshot is set as art or fails.
     * It shows a different message depending on the [result].
     */
    private fun onSetAsArtResult(result: SetAsCover, artType: ArtType) {
        toast(
            when (result) {
                SetAsCover.Success ->
                    when (artType) {
                        ArtType.Cover -> MR.strings.cover_updated
                        ArtType.Background -> AYMR.strings.background_updated
                        ArtType.Thumbnail -> AYMR.strings.thumbnail_updated
                    }
                SetAsCover.AddToLibraryFirst -> MR.strings.notification_first_add_to_library
                SetAsCover.Error -> MR.strings.notification_cover_update_failed
            },
        )
    }

    private fun changeVideoAspect(aspect: VideoAspect) {
        var ratio = -1.0
        val pan: Double
        when (aspect) {
            VideoAspect.Crop -> {
                pan = 1.0
            }

            VideoAspect.Fit -> {
                pan = 0.0
                mpv.setPropertyDouble("panscan", 0.0)
            }

            VideoAspect.Stretch -> {
                val dm = DisplayMetrics()
                windowManager.defaultDisplay.getRealMetrics(dm)
                ratio = dm.widthPixels / dm.heightPixels.toDouble()
                pan = 0.0
            }
        }
        viewModel.setAspect(aspect, pan, ratio)
    }

    private fun cycleRotations() {
        requestedOrientation = when (requestedOrientation) {
            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE,
            ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE,
            -> {
                playerPreferences.defaultPlayerOrientationType().set(PlayerOrientation.SensorPortrait)
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
            }

            else -> {
                playerPreferences.defaultPlayerOrientationType().set(PlayerOrientation.SensorLandscape)
                ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
            }
        }
    }

    private fun toggleShowSoftwareKeyboard() {
        if (inputMethodManager.isActive) {
            forceHideSoftwareKeyboard()
        } else {
            forceShowSoftwareKeyboard()
        }
    }

    private fun forceShowSoftwareKeyboard() {
        inputMethodManager.toggleSoftInput(InputMethodManager.SHOW_FORCED, 0)
    }

    private fun forceHideSoftwareKeyboard() {
        inputMethodManager.toggleSoftInput(InputMethodManager.SHOW_IMPLICIT, 0)
    }

    private fun fileLoaded() {
        if (player.isExiting) return

        setMpvOptions()
        setMpvMediaTitle()
        setupPlayerOrientation()
        setupChapters()
        viewModel.checkFileLoaded()
        updateDiscordRPC(exitingPlayer = false)

        // aniSkip stuff
        viewModel.viewModelScope.launchIO {
            if (viewModel.introSkipEnabled && playerPreferences.aniSkipEnabled().get() &&
                !(playerPreferences.disableAniSkipOnChapters().get() && viewModel.getChapterCount() > 0)
            ) {
                viewModel.aniSkipResponse(viewModel.duration)?.let {
                    viewModel.addTimestamps(it)
                }
            }
        }
    }

    private fun setMpvOptions() {
        if (player.isExiting) return
        val video = viewModel.currentVideo.value ?: return

        // Only check for `MPV_ARGS_TAG` on downloaded videos
        if (listOf("file", "content", "data").none { video.videoUrl.startsWith(it) }) {
            return
        }

        try {
            val metadata = mpv.getPropertyString("metadata")?.let {
                Json.decodeFromString<Map<String, String>>(it)
            } ?: return

            val opts = metadata[Video.MPV_ARGS_TAG]
                ?.split(";")
                ?.map { it.split("=", limit = 2) }
                ?: return

            opts.forEach { parts ->
                // AY -->
                if (parts.size == 2) {
                    val (option, value) = parts
                    // <-- AY
                    mpv.setPropertyString(option, value)
                }
            }
        } catch (e: Exception) {
            logcat(LogPriority.ERROR, e) { "Failed to read video metadata" }
        }
    }

    private fun setupChapters() {
        if (player.isExiting) return

        val timestamps = viewModel.currentVideo.value?.timestamps?.takeIf { it.isNotEmpty() }
            ?.map { timestamp ->
                if (timestamp.name.isEmpty() && timestamp.type != ChapterType.Other) {
                    timestamp.copy(
                        name = timestamp.type.getStringRes()?.let(::stringResource) ?: "",
                    )
                } else {
                    timestamp
                }
            }
            ?: return

        viewModel.addTimestamps(timestamps)
    }

    private fun setMpvMediaTitle() {
        if (player.isExiting) return
        val anime = viewModel.currentAnime.value ?: return
        val episode = viewModel.currentEpisode.value ?: return

        // Write to mpv table
        mpv.setPropertyString("user-data/current-anime/episode-title", episode.name)

        val formattedEp = eu.kanade.presentation.util.formatEpisodeNumber(
            episode.episode_number.toDouble(),
            episode.name,
        )
        val epNumber = formattedEp.toIntOrNull()?.toString()?.padStart(2, '0') ?: formattedEp

        val title = stringResource(
            AYMR.strings.mpv_media_title,
            anime.title,
            epNumber,
            episode.name,
        )

        mpv.setPropertyString("force-media-title", title)
    }

    private fun endFile(eofReached: Boolean) {
        if (eofReached && playerPreferences.autoplayEnabled().get()) {
            viewModel.changeEpisode(previous = false, autoPlay = true)
        }
    }

    // AM (DISCORD) -->
    private fun updateDiscordRPC(exitingPlayer: Boolean) {
        val manager =
            runCatching { Injekt.get<eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager>() }.getOrNull()
                ?: return
        if (exitingPlayer) {
            manager.restoreLastNavigationPresence(isIncognito = viewModel.incognitoMode)
            return
        }
        val anime = viewModel.currentAnime.value ?: return
        val episode = viewModel.currentEpisode.value ?: return
        val posMs = (viewModel.pos ?: 0).toLong() * 1000L
        val durMs = (viewModel.duration ?: 0).toLong() * 1000L
        val sourceName = runCatching {
            Injekt.get<tachiyomi.domain.source.service.SourceManager>().get(anime.source)?.name
        }.getOrNull()
        val sourceIsNsfw = runCatching {
            Injekt.get<eu.kanade.tachiyomi.extension.ExtensionManager>()
                .installedExtensionsFlow.value
                .firstOrNull { ext -> ext.sources.any { it.id == anime.source } }
                ?.isNsfw == true
        }.getOrDefault(false)
        val meta = manager.buildSafeMetadata(
            workId = anime.id,
            title = anime.title,
            genres = anime.genre.orEmpty(),
            description = anime.description,
            sourceName = sourceName,
            sourceIsNsfw = sourceIsNsfw,
        )
        manager.updateAnimePresence(
            title = anime.title,
            episodeLabel = episode.name,
            positionMs = posMs,
            durationMs = durMs,
            isPaused = viewModel.paused ?: false,
            coverUrl = anime.thumbnailUrl,
            isLocalOrPrivate = anime.source == 0L,
            isNsfw = sourceIsNsfw,
            isIncognito = viewModel.incognitoMode,
            metadata = meta,
        )
    }
}
