package eu.kanade.tachiyomi.ui.browse.external

import android.content.Context
import android.content.Intent
import android.content.pm.ActivityInfo
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.util.Log
import android.view.SurfaceHolder
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Audiotrack
import androidx.compose.material.icons.filled.ClosedCaption
import androidx.compose.material.icons.filled.Forward10
import androidx.compose.material.icons.filled.HighQuality
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.ScreenRotation
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.lifecycle.lifecycleScope
import animiru.feature.mpvfiles.MpvConfig
import eu.kanade.domain.gamification.NoxGamificationManager
import eu.kanade.tachiyomi.ui.player.AniyomiMPVView
import eu.kanade.tachiyomi.ui.player.PlayerOrientation
import eu.kanade.tachiyomi.ui.player.settings.PlayerPreferences
import `is`.xyz.mpv.MPV
import `is`.xyz.mpv.MPVNode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

@Serializable
data class StreamCandidate(
    val url: String,
    val label: String,
    val headers: Map<String, String> = emptyMap(),
    val subtitles: List<String> = emptyList(),
)

data class PlayerTrackInfo(
    val id: Int,
    val type: String, // "audio" | "sub"
    val title: String,
    val lang: String,
    val selected: Boolean,
)

/**
 * Pure policy helper for AD03-03/04 unit tests: resolves Android ActivityInfo orientation
 * from [PlayerPreferences] orientation enum, defaulting to automatic landscape for media playback.
 */
object ExternalStreamPlayerPolicy {
    const val LOAD_TIMEOUT_MS: Long = 18_000L
    const val HWDEC_FALLBACK_AFTER_MS: Long = 4_500L
    const val DEFAULT_USER_AGENT: String =
        "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

    fun resolveRequestedOrientation(pref: PlayerOrientation): Int = when (pref) {
        PlayerOrientation.SensorLandscape -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        PlayerOrientation.Landscape -> ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE
        PlayerOrientation.ReverseLandscape -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_LANDSCAPE
        PlayerOrientation.Portrait -> ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
        PlayerOrientation.SensorPortrait -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
        PlayerOrientation.ReversePortrait -> ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
        PlayerOrientation.Free,
        PlayerOrientation.Video,
        -> ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
    }

    fun classifyPlaybackError(raw: String): String {
        val lo = raw.lowercase(Locale.ROOT)
        return when {
            "403" in lo || "forbidden" in lo -> "O servidor recusou o acesso (HTTP 403). Tente outro servidor ou qualidade."
            "404" in lo || "not found" in lo -> "Vídeo não encontrado neste servidor (HTTP 404). Tente outro servidor."
            "429" in lo -> "Muitas requisições ao servidor (HTTP 429). Aguarde ou troque de servidor."
            "ssl" in lo || "tls" in lo || "certificate" in lo -> "Falha na verificação segura (TLS/SSL) com o servidor de vídeo."
            "timeout" in lo || "timed out" in lo -> "Tempo limite esgotado ao conectar ao servidor de vídeo."
            "codec" in lo || "decoder" in lo -> "Erro ao decodificar o vídeo neste dispositivo. Tente outro servidor ou qualidade."
            "unrecognized" in lo || "could not open" in lo || "failed to open" in lo ->
                "Não foi possível abrir o stream neste servidor. Tente outra qualidade ou servidor."
            raw.isBlank() -> "Não foi possível reproduzir este stream. Tente novamente ou escolha outro servidor."
            else -> raw.take(220)
        }
    }

    fun computeNextResumePosition(posSec: Double, durSec: Double): Double {
        if (durSec <= 10.0) return 0.0
        val ratio = posSec / durSec
        return if (ratio >= 0.94 || posSec < 5.0) 0.0 else posSec
    }

    fun nextUntriedCandidateIndex(
        candidatesCount: Int,
        currentIndex: Int,
        triedIndices: Set<Int>,
        isUrlValid: (Int) -> Boolean = { true },
    ): Int? {
        if (candidatesCount <= 1) return null
        val visited = triedIndices + currentIndex
        return (0 until candidatesCount).firstOrNull { it !in visited && isUrlValid(it) }
    }

    fun dedupePlayerTitle(base: String, subtitle: String? = null): String {
        var cleanBase = base.trim()
        val parts = cleanBase.split(Regex("\\s*[—–]\\s*")).map { it.trim() }.filter { it.isNotEmpty() }
        if (parts.size >= 2 && parts.all { it.equals(parts.first(), ignoreCase = true) }) {
            cleanBase = parts.first()
        }
        val cleanSub = subtitle.orEmpty().trim()
        return when {
            cleanSub.isNotEmpty() && !cleanSub.equals(cleanBase, ignoreCase = true) ->
                if (cleanBase.isNotEmpty()) "$cleanBase — $cleanSub" else cleanSub
            cleanBase.isNotEmpty() -> cleanBase
            cleanSub.isNotEmpty() -> cleanSub
            else -> "Project Nox"
        }
    }

    /**
     * Scopes FFmpeg `demuxer-lavf-o` so disguised CDN HLS segments (`.js`, `.jpg`, `.woff2`,
     * `.webp`) play for remote HTTP(S) streams without weakening local-file checks or adding
     * the `file` protocol to remote playlists.
     */
    fun buildDemuxerLavfOptions(url: String): String {
        val base = "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5,reconnect_on_network_error=1,reconnect_on_http_error=4xx,5xx"
        val trimmed = url.trim().lowercase(Locale.ROOT)
        return if (trimmed.startsWith("http://") || trimmed.startsWith("https://")) {
            "$base,protocol_whitelist=%30%http,https,tls,tcp,crypto,data,allowed_extensions=ALL,extension_picky=0,http_persistent=0"
        } else {
            base
        }
    }
}

/**
 * Full-featured internal libmpv player for external ecosystem streams
 * (Stremio / FenixFlix, Nuvio JS, CloudStream) with:
 * - Guaranteed MpvConfig CA bundle extraction BEFORE MPV init (fixes TLS black screen on HTTPS streams!)
 * - Explicit aid=auto & sid=auto override (AniyomiMPVView sets "no")
 * - Proper vo restoration on SurfaceHolder.surfaceCreated (fixes black screen on rotation/resume)
 * - Automatic landscape orientation + immersive fullscreen + manual rotate without restart
 * - MPV EventObserver, 18s bounded loading timeout, automatic HW->SW decoder fallback
 * - Alternate server/quality switcher, audio & subtitle track picker, resume position persistence
 */
class ExternalStreamPlayerActivity : ComponentActivity(), MPV.EventObserver, MPV.LogObserver {

    private lateinit var mpv: MPV
    private lateinit var playerView: AniyomiMPVView

    private val jsonCodec = Json { ignoreUnknownKeys = true }
    private var candidates: List<StreamCandidate> = emptyList()
    private var currentCandidateIndex by mutableIntStateOf(0)
    private var activeUrl: String = ""
    private var activeHeadersJson: String = ""
    private var activeSubsJson: String = ""
    private var activeVo: String = "gpu"
    private var streamKey: String = ""

    private var streamTitle by mutableStateOf("Streaming")
    private var activeLabel by mutableStateOf("")
    private var isPaused by mutableStateOf(false)
    private var isBuffering by mutableStateOf(true)
    private var loadingStage by mutableStateOf("Conectando ao servidor...")
    private var positionSec by mutableDoubleStateOf(0.0)
    private var durationSec by mutableDoubleStateOf(0.0)
    private var errorText by mutableStateOf<String?>(null)
    private var controlsVisible by mutableStateOf(true)
    private var lastInteractionMs by mutableLongStateOf(0L)
    private var isPortraitOverride by mutableStateOf(false)
    private var controlsLayout by mutableStateOf("bottom_centered")

    private var showQualityDialog by mutableStateOf(false)
    private var showAudioDialog by mutableStateOf(false)
    private var showSubsDialog by mutableStateOf(false)
    private var availableAudioTracks by mutableStateOf<List<PlayerTrackInfo>>(emptyList())
    private var availableSubTracks by mutableStateOf<List<PlayerTrackInfo>>(emptyList())
    private var activeHwdec by mutableStateOf("auto-safe")

    @Volatile
    private var startedAtMs: Long = 0L
    @Volatile
    private var fileLoadedAtMs: Long = 0L
    @Volatile
    private var firstFrameLogged = false
    @Volatile
    private var loadIssued = false
    @Volatile
    private var surfaceReady = false
    @Volatile
    private var userPaused = false
    @Volatile
    private var hwFallbackAttempted = false
    private val triedCandidateIndices = mutableSetOf<Int>()
    @Volatile
    private var pendingSeekSec: Double = 0.0
    @Volatile
    private var lastMpvError: String = ""
    @Volatile
    private var hasReportedStreamingMinute = false
    @Volatile
    private var isDestroying = false
    private val closeOnce = AtomicBoolean(false)

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        applyCutoutAndImmersive()

        // AD03-04: automatic landscape orientation honoring user player preference
        val orientationPref = runCatching {
            Injekt.get<PlayerPreferences>().defaultPlayerOrientationType().get()
        }.getOrDefault(PlayerOrientation.SensorLandscape)
        requestedOrientation = ExternalStreamPlayerPolicy.resolveRequestedOrientation(orientationPref)
        val isPortraitPref = requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_PORTRAIT ||
            requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT ||
            requestedOrientation == ActivityInfo.SCREEN_ORIENTATION_REVERSE_PORTRAIT
        controlsLayout = runCatching {
            Injekt.get<PlayerPreferences>().playerControlsLayout().get()
        }.getOrDefault("bottom_centered")
        isPortraitOverride = isPortraitPref

        val initialUrl = intent.getStringExtra(EXTRA_URL).orEmpty().trim()
        streamTitle = intent.getStringExtra(EXTRA_TITLE).orEmpty().ifBlank { "Streaming" }
        val headersJson = intent.getStringExtra(EXTRA_HEADERS_JSON).orEmpty()
        val subsJson = intent.getStringExtra(EXTRA_SUBTITLES_JSON).orEmpty()
        val streamsJson = intent.getStringExtra(EXTRA_STREAMS_JSON).orEmpty()
        streamKey = intent.getStringExtra(EXTRA_STREAM_KEY).orEmpty().ifBlank { streamTitle }
        lastInteractionMs = SystemClock.elapsedRealtime()

        candidates = parseCandidates(streamsJson, initialUrl, streamTitle, headersJson, subsJson)
        currentCandidateIndex = candidates.indexOfFirst { it.url == initialUrl }.coerceAtLeast(0)
        val initial = candidates.getOrNull(currentCandidateIndex)
        activeUrl = initial?.url ?: initialUrl
        activeLabel = initial?.label.orEmpty()
        activeHeadersJson = if (initial != null && initial.headers.isNotEmpty()) {
            runCatching { jsonCodec.encodeToString(initial.headers) }.getOrDefault(headersJson)
        } else {
            headersJson
        }
        activeSubsJson = if (initial != null && initial.subtitles.isNotEmpty()) {
            runCatching { jsonCodec.encodeToString(initial.subtitles) }.getOrDefault(subsJson)
        } else {
            subsJson
        }
        pendingSeekSec = loadSavedPosition(streamKey)

        if (activeUrl.isBlank()) {
            errorText = "URL de streaming vazia."
            isBuffering = false
        }

        // AD03-03 CRITICAL FIX #1: Ensure MpvConfig CA bundle (cacert.pem) exists BEFORE MPV init!
        ensureMpvCaBundle()

        val cachePath = applicationContext.cacheDir.path
        val mpvDir = File(filesDir, MpvConfig.MPV_DIR).apply { mkdirs() }
        val caFile = File(mpvDir, "cacert.pem")
        Log.i(TAG, "NOX_EXT_STREAM_PLAYBACK ca_bundle exists=${caFile.exists()} bytes=${if (caFile.exists()) caFile.length() else 0}")

        runCatching { activeCloseLatch.get()?.await(2500L, TimeUnit.MILLISECONDS) }
        mpv = MPV(applicationContext) {
            it.setOptionString("config", "no")
            it.setOptionString("config-dir", mpvDir.absolutePath)
            it.setOptionString("gpu-shader-cache-dir", cachePath)
            it.setOptionString("icc-cache-dir", cachePath)
            it.setOptionString("keep-open", "yes")
            it.setOptionString("cache", "yes")
            it.setOptionString("cache-pause", "yes")
            it.setOptionString("cache-pause-initial", "no")
            it.setOptionString("cache-pause-wait", "0.5")
            it.setOptionString("network-timeout", "20")
            it.setOptionString("force-seekable", "yes")
            it.setOptionString("demuxer-lavf-o", "reconnect=1,reconnect_streamed=1,reconnect_delay_max=5,reconnect_on_network_error=1,reconnect_on_http_error=4xx,5xx")
            it.setOptionString("stream-lavf-o", "multiple_requests=1")
            it.setOptionString("ao", "audiotrack,opensles")
        }
        playerView = AniyomiMPVView(this, null)
        runCatching {
            playerView.init(mpv)
            activeVo = runCatching { mpv.getPropertyString("vo")?.takeIf { it.isNotBlank() && it != "null" } }.getOrNull() ?: "gpu"
            // AD03-03 CRITICAL FIX #2: AniyomiMPVView.init sets aid="no", sid="no" for PlayerViewModel.
            // External stream playback MUST re-enable automatic audio & subtitle selection!
            mpv.setOptionString("aid", "auto")
            mpv.setOptionString("sid", "auto")
            mpv.setOptionString("vid", "auto")
            mpv.setOptionString("vo", activeVo)
            mpv.setOptionString("hwdec", "auto-safe")
            mpv.setOptionString("hwdec-codecs", "all")
            mpv.setOptionString("user-agent", ExternalStreamPlayerPolicy.DEFAULT_USER_AGENT)
            if (caFile.exists() && caFile.length() > 1024) {
                mpv.setOptionString("tls-verify", "yes")
                mpv.setOptionString("tls-ca-file", caFile.absolutePath)
            } else {
                Log.w(TAG, "NOX_EXT_STREAM_PLAYBACK ca_bundle_missing_falling_back")
                mpv.setOptionString("tls-verify", "no")
            }
            applyStreamHeaders(activeHeadersJson)
            mpv.setPropertyBoolean("pause", false)
            mpv.addObserver(this)
            mpv.addLogObserver(this)
            mpv.observeProperty("paused-for-cache", MPV.mpvFormat.MPV_FORMAT_FLAG)
            mpv.observeProperty("core-idle", MPV.mpvFormat.MPV_FORMAT_FLAG)
            mpv.observeProperty("eof-reached", MPV.mpvFormat.MPV_FORMAT_FLAG)
            mpv.observeProperty("hwdec-current", MPV.mpvFormat.MPV_FORMAT_STRING)
            mpv.observeProperty("track-list/count", MPV.mpvFormat.MPV_FORMAT_INT64)
        }.onFailure { err ->
            errorText = ExternalStreamPlayerPolicy.classifyPlaybackError(err.message.orEmpty())
            isBuffering = false
            Log.e(TAG, "NOX_EXT_STREAM_PLAYBACK init_error=${err.message}", err)
        }

        playerView.holder.addCallback(object : SurfaceHolder.Callback {
            override fun surfaceCreated(holder: SurfaceHolder) {
                surfaceReady = true
                // AD03-03 CRITICAL FIX #3: Restore vo after surface recreation (prevents permanent black screen!)
                runCatching {
                    mpv.setPropertyString("vo", activeVo)
                    mpv.setPropertyString("vid", "auto")
                }
                lifecycleScope.launch {
                    delay(120)
                    if (!loadIssued && activeUrl.isNotBlank() && errorText == null) {
                        issueLoad(activeUrl, activeHeadersJson, activeSubsJson)
                    }
                }
            }

            override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
                if (width > 0 && height > 0) {
                    runCatching { mpv.setPropertyString("android-surface-size", "${width}x${height}") }
                }
            }

            override fun surfaceDestroyed(holder: SurfaceHolder) {
                surfaceReady = false
                if (isDestroying) return
                runCatching { mpv.setPropertyString("vo", "null") }
            }
        })

        lifecycleScope.launch {
            var tickCount = 0
            while (isActive && !isDestroying) {
                delay(250)
                if (isDestroying) break
                val now = SystemClock.elapsedRealtime()
                val snap = withContext(Dispatchers.IO) {
                    if (isDestroying) return@withContext null
                    Triple(
                        Triple(
                            runCatching { mpv.getPropertyDouble("time-pos") ?: 0.0 }.getOrDefault(0.0),
                            runCatching { mpv.getPropertyDouble("duration") ?: 0.0 }.getOrDefault(0.0),
                            runCatching { mpv.getPropertyBoolean("pause") ?: false }.getOrDefault(false),
                        ),
                        Triple(
                            runCatching { mpv.getPropertyInt("video-params/w") ?: 0 }.getOrDefault(0),
                            runCatching { mpv.getPropertyInt("video-params/h") ?: 0 }.getOrDefault(0),
                            runCatching { mpv.getPropertyBoolean("paused-for-cache") ?: false }.getOrDefault(false),
                        ),
                        Pair(
                            runCatching { mpv.getPropertyString("aid") ?: "no" }.getOrDefault("no"),
                            runCatching { mpv.getPropertyString("hwdec-current") ?: "" }.getOrDefault(""),
                        ),
                    )
                } ?: break
                if (isDestroying) break
                val (pos, dur, paused) = snap.first
                val (w, h, pfc) = snap.second
                val (aid, hwCur) = snap.third
                if (hwCur.isNotBlank()) activeHwdec = hwCur

                if (!userPaused && loadIssued && dur > 0.0 && paused && errorText == null && !isDestroying) {
                    runCatching { mpv.setPropertyBoolean("pause", false) }
                }

                positionSec = pos
                durationSec = dur
                isPaused = paused

                if (w > 0 && pos > 0.05) {
                    if (!firstFrameLogged) {
                        firstFrameLogged = true
                        val elapsed = now - startedAtMs
                        updateDiscordStreamingPresence(exiting = false)
                        Log.i(
                            TAG,
                            "NOX_EXT_STREAM_PLAYBACK first_frame_ms=$elapsed width=$w height=$h duration=$dur pos=$pos aid=$aid hwdec=$activeHwdec orientation=${requestedOrientation}",
                        )
                    }
                    isBuffering = pfc
                    if (pendingSeekSec > 5.0 && dur > pendingSeekSec + 5.0) {
                        val resumeAt = pendingSeekSec
                        pendingSeekSec = 0.0
                        runCatching { mpv.command("seek", resumeAt.toString(), "absolute") }
                    }
                    if (!hasReportedStreamingMinute && pos >= 60.0) {
                        hasReportedStreamingMinute = true
                        runCatching {
                            Injekt.get<NoxGamificationManager>().recordMetric(
                                metricKey = "streaming_minutes_watched",
                                eventKey = "ext_stream:${streamKey}:${System.currentTimeMillis() / 60_000}",
                                delta = 1,
                            )
                        }
                    }
                } else if (loadIssued && errorText == null) {
                    isBuffering = true
                    val sinceLoad = now - startedAtMs
                    // AD03-03: Automatic HW -> SW decoder fallback if file loaded with duration/audio but 0 video frame
                    if (!hwFallbackAttempted && fileLoadedAtMs > 0L && now - fileLoadedAtMs > ExternalStreamPlayerPolicy.HWDEC_FALLBACK_AFTER_MS && w == 0) {
                        hwFallbackAttempted = true
                        Log.w(TAG, "NOX_EXT_STREAM_PLAYBACK hwdec_fallback=sw pos=$pos dur=$dur")
                        loadingStage = "Alternando para decodificador por software..."
                        runCatching {
                            mpv.setOptionString("hwdec", "no")
                            mpv.setPropertyString("hwdec", "no")
                            activeHwdec = "no"
                            mpv.command("loadfile", activeUrl, "replace", "0", "pause=no")
                        }
                    } else if (sinceLoad >= ExternalStreamPlayerPolicy.LOAD_TIMEOUT_MS) {
                        val nextIdx = findNextUntriedCandidate()
                        if (nextIdx != null) {
                            triedCandidateIndices.add(currentCandidateIndex)
                            runCatching {
                                Injekt.get<NoxGamificationManager>().recordMetric(
                                    metricKey = "stream_auto_failover",
                                    eventKey = "failover:${streamKey}:$currentCandidateIndex->$nextIdx",
                                    delta = 1,
                                )
                            }
                            loadingStage = "Servidor indisponível — tentando servidor ${nextIdx + 1}/${candidates.size}..."
                            Log.w(TAG, "NOX_EXT_STREAM_PLAYBACK auto_failover_timeout from=$currentCandidateIndex to=$nextIdx total=${candidates.size}")
                            switchCandidate(nextIdx, autoFailover = true)
                        } else {
                            val cause = if (lastMpvError.isNotBlank()) {
                                ExternalStreamPlayerPolicy.classifyPlaybackError(lastMpvError)
                            } else {
                                "Tempo limite esgotado ao carregar o stream (18s). Tente novamente ou escolha outro servidor/qualidade."
                            }
                            errorText = cause
                            isBuffering = false
                            controlsVisible = true
                            Log.e(TAG, "NOX_EXT_STREAM_PLAYBACK timeout_ms=$sinceLoad cause='$cause'")
                        }
                    } else if (fileLoadedAtMs > 0L) {
                        loadingStage = "Carregando vídeo e áudio..."
                    } else if (pfc) {
                        loadingStage = "Armazenando em buffer..."
                    }
                }

                // Auto-hide HUD after 3.5s while actively playing
                if (controlsVisible && !isPaused && !isBuffering && errorText == null &&
                    !showQualityDialog && !showAudioDialog && !showSubsDialog &&
                    (now - lastInteractionMs) > 3_500L
                ) {
                    controlsVisible = false
                }

                tickCount += 1
                if (tickCount % 20 == 0) {
                    refreshTrackLists()
                    savePosition(streamKey, positionSec, durationSec)
                    if (firstFrameLogged) updateDiscordStreamingPresence(exiting = false)
                }
                if (tickCount % 40 == 0) {
                    Log.i(
                        TAG,
                        "NOX_EXT_STREAM_PLAYBACK tick pos=%.2f dur=%.2f w=%d h=%d aid=%s hwdec=%s paused=%s pfc=%s"
                            .format(Locale.US, pos, dur, w, h, aid, activeHwdec, paused, pfc),
                    )
                }
            }
        }

        setContent {
            LaunchedEffect(Unit) {
                Log.i(TAG, "NOX_EXT_STREAM_PLAYBACK opened title='$streamTitle' candidates=${candidates.size} orient=$requestedOrientation")
                delay(700)
                if (!loadIssued && activeUrl.isNotBlank() && errorText == null) {
                    issueLoad(activeUrl, activeHeadersJson, activeSubsJson)
                }
            }
            MaterialTheme {
                Box(
                    modifier = Modifier
                        .fillMaxSize()
                        .background(Color.Black)
                        .clickable(
                            interactionSource = remember { MutableInteractionSource() },
                            indication = null,
                        ) {
                            controlsVisible = !controlsVisible
                            lastInteractionMs = SystemClock.elapsedRealtime()
                        },
                ) {
                    AndroidView(
                        factory = { playerView },
                        modifier = Modifier.fillMaxSize(),
                    )

                    // Centered loading / buffering indicator
                    if (isBuffering && errorText == null) {
                        Column(
                            modifier = Modifier
                                .align(Alignment.Center)
                                .background(Color.Black.copy(alpha = 0.65f), RoundedCornerShape(16.dp))
                                .padding(horizontal = 24.dp, vertical = 18.dp),
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(10.dp),
                        ) {
                            CircularProgressIndicator(
                                color = Color(0xFFA855F7),
                                strokeWidth = 3.dp,
                                modifier = Modifier.size(36.dp),
                            )
                            Text(
                                text = loadingStage,
                                color = Color.White,
                                style = MaterialTheme.typography.bodyMedium,
                            )
                            if (activeLabel.isNotBlank()) {
                                Text(
                                    text = activeLabel,
                                    color = Color.White.copy(alpha = 0.72f),
                                    style = MaterialTheme.typography.labelSmall,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                )
                            }
                        }
                    }

                    // Actionable PT-BR recovery card on error/timeout
                    errorText?.let { err ->
                        Surface(
                            color = Color(0xEE181024),
                            shape = RoundedCornerShape(18.dp),
                            modifier = Modifier
                                .align(Alignment.Center)
                                .padding(24.dp)
                                .widthIn(max = 460.dp),
                        ) {
                            Column(
                                modifier = Modifier.padding(20.dp),
                                verticalArrangement = Arrangement.spacedBy(12.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = "Não foi possível reproduzir",
                                    color = Color.White,
                                    style = MaterialTheme.typography.titleMedium,
                                    fontWeight = FontWeight.SemiBold,
                                )
                                Text(
                                    text = err,
                                    color = Color.White.copy(alpha = 0.85f),
                                    style = MaterialTheme.typography.bodySmall,
                                )
                                Row(
                                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Button(onClick = { retryCurrentStream() }) {
                                        Icon(Icons.Filled.Refresh, contentDescription = null, modifier = Modifier.size(18.dp))
                                        Spacer(Modifier.size(6.dp))
                                        Text("Tentar novamente")
                                    }
                                    if (candidates.size > 1) {
                                        OutlinedButton(
                                            onClick = { showQualityDialog = true },
                                            colors = ButtonDefaults.outlinedButtonColors(contentColor = Color.White),
                                            border = BorderStroke(1.dp, Color.White.copy(alpha = 0.65f)),
                                        ) {
                                            Text("Trocar servidor")
                                        }
                                    }
                                    TextButton(onClick = { finish() }) {
                                        Text("Voltar", color = Color.White)
                                    }
                                }
                            }
                        }
                    }

                    // AD04-01 Alternative A: Center viewport overlay transport
                    AnimatedVisibility(
                        visible = controlsLayout == "center_overlay" && controlsVisible && errorText == null,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.align(Alignment.Center),
                    ) {
                        Row(
                            modifier = Modifier
                                .background(Color.Black.copy(alpha = 0.45f), RoundedCornerShape(999.dp))
                                .padding(horizontal = 20.dp, vertical = 12.dp),
                            horizontalArrangement = Arrangement.spacedBy(18.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            IconButton(
                                onClick = {
                                    lastInteractionMs = SystemClock.elapsedRealtime()
                                    runCatching { mpv.command("seek", "-10", "relative") }
                                },
                                modifier = Modifier
                                    .size(52.dp)
                                    .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(50)),
                            ) {
                                Icon(Icons.Filled.Replay10, contentDescription = "Voltar 10s", tint = Color.White, modifier = Modifier.size(30.dp))
                            }
                            IconButton(
                                onClick = {
                                    lastInteractionMs = SystemClock.elapsedRealtime()
                                    val next = !isPaused
                                    userPaused = next
                                    runCatching { mpv.setPropertyBoolean("pause", next) }
                                    isPaused = next
                                    if (firstFrameLogged) updateDiscordStreamingPresence(exiting = false)
                                },
                                modifier = Modifier
                                    .size(68.dp)
                                    .background(Color(0xFF9333EA), RoundedCornerShape(50)),
                            ) {
                                Icon(
                                    if (isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                    contentDescription = if (isPaused) "Reproduzir" else "Pausar",
                                    tint = Color.White,
                                    modifier = Modifier.size(38.dp),
                                )
                            }
                            IconButton(
                                onClick = {
                                    lastInteractionMs = SystemClock.elapsedRealtime()
                                    runCatching { mpv.command("seek", "10", "relative") }
                                },
                                modifier = Modifier
                                    .size(52.dp)
                                    .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(50)),
                            ) {
                                Icon(Icons.Filled.Forward10, contentDescription = "Avançar 10s", tint = Color.White, modifier = Modifier.size(30.dp))
                            }
                        }
                    }

                    // HUD overlay with auto-hide
                    AnimatedVisibility(
                        visible = controlsVisible && errorText == null,
                        enter = fadeIn(),
                        exit = fadeOut(),
                        modifier = Modifier.fillMaxSize(),
                    ) {
                        Column(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(
                                    Brush.verticalGradient(
                                        0f to Color.Black.copy(alpha = 0.68f),
                                        0.25f to Color.Transparent,
                                        0.72f to Color.Transparent,
                                        1f to Color.Black.copy(alpha = 0.78f),
                                    ),
                                )
                                .safeDrawingPadding()
                                .padding(horizontal = 12.dp, vertical = 8.dp),
                            verticalArrangement = Arrangement.SpaceBetween,
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                IconButton(onClick = { finish() }) {
                                    Icon(Icons.AutoMirrored.Filled.ArrowBack, contentDescription = "Voltar", tint = Color.White)
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = streamTitle,
                                        color = Color.White,
                                        style = MaterialTheme.typography.titleMedium,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    if (activeLabel.isNotBlank()) {
                                        Text(
                                            text = activeLabel,
                                            color = Color.White.copy(alpha = 0.78f),
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                                if (candidates.size > 1) {
                                    IconButton(onClick = {
                                        lastInteractionMs = SystemClock.elapsedRealtime()
                                        showQualityDialog = true
                                    }) {
                                        Icon(Icons.Filled.HighQuality, contentDescription = "Qualidade / Servidor", tint = Color.White)
                                    }
                                }
                                IconButton(onClick = {
                                    refreshTrackLists()
                                    lastInteractionMs = SystemClock.elapsedRealtime()
                                    showAudioDialog = true
                                }) {
                                    Icon(Icons.Filled.Audiotrack, contentDescription = "Áudio", tint = Color.White)
                                }
                                IconButton(onClick = {
                                    refreshTrackLists()
                                    lastInteractionMs = SystemClock.elapsedRealtime()
                                    showSubsDialog = true
                                }) {
                                    Icon(Icons.Filled.ClosedCaption, contentDescription = "Legendas", tint = Color.White)
                                }
                                IconButton(onClick = {
                                    isPortraitOverride = !isPortraitOverride
                                    requestedOrientation = if (isPortraitOverride) {
                                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_PORTRAIT
                                    } else {
                                        ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
                                    }
                                    lastInteractionMs = SystemClock.elapsedRealtime()
                                }) {
                                    Icon(Icons.Filled.ScreenRotation, contentDescription = "Alternar orientação", tint = Color.White)
                                }
                            }

                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                ) {
                                    Text(formatTime(positionSec), color = Color.White, style = MaterialTheme.typography.labelMedium)
                                    Text(formatTime(durationSec), color = Color.White, style = MaterialTheme.typography.labelMedium)
                                }
                                if (durationSec > 1.0) {
                                    Slider(
                                        value = positionSec.coerceIn(0.0, durationSec).toFloat(),
                                        onValueChange = { target ->
                                            lastInteractionMs = SystemClock.elapsedRealtime()
                                            positionSec = target.toDouble()
                                            runCatching { mpv.command("seek", target.toString(), "absolute") }
                                        },
                                        valueRange = 0f..durationSec.toFloat(),
                                    )
                                }
                                // AD04-01 Alternative B (default): prominent centered circular transport controls
                                if (controlsLayout != "center_overlay") {
                                    Row(
                                        modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
                                        horizontalArrangement = Arrangement.spacedBy(18.dp, Alignment.CenterHorizontally),
                                        verticalAlignment = Alignment.CenterVertically,
                                    ) {
                                        IconButton(
                                            onClick = {
                                                lastInteractionMs = SystemClock.elapsedRealtime()
                                                runCatching { mpv.command("seek", "-10", "relative") }
                                            },
                                            modifier = Modifier
                                                .size(46.dp)
                                                .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(50)),
                                        ) {
                                            Icon(Icons.Filled.Replay10, contentDescription = "Voltar 10s", tint = Color.White, modifier = Modifier.size(26.dp))
                                        }
                                        IconButton(
                                            onClick = {
                                                lastInteractionMs = SystemClock.elapsedRealtime()
                                                val next = !isPaused
                                                userPaused = next
                                                runCatching { mpv.setPropertyBoolean("pause", next) }
                                                isPaused = next
                                                if (firstFrameLogged) updateDiscordStreamingPresence(exiting = false)
                                            },
                                            modifier = Modifier
                                                .size(60.dp)
                                                .background(Color(0xFF9333EA), RoundedCornerShape(50)),
                                        ) {
                                            Icon(
                                                if (isPaused) Icons.Filled.PlayArrow else Icons.Filled.Pause,
                                                contentDescription = if (isPaused) "Reproduzir" else "Pausar",
                                                tint = Color.White,
                                                modifier = Modifier.size(34.dp),
                                            )
                                        }
                                        IconButton(
                                            onClick = {
                                                lastInteractionMs = SystemClock.elapsedRealtime()
                                                runCatching { mpv.command("seek", "10", "relative") }
                                            },
                                            modifier = Modifier
                                                .size(46.dp)
                                                .background(Color.White.copy(alpha = 0.14f), RoundedCornerShape(50)),
                                        ) {
                                            Icon(Icons.Filled.Forward10, contentDescription = "Avançar 10s", tint = Color.White, modifier = Modifier.size(26.dp))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                if (showQualityDialog) {
                    AlertDialog(
                        onDismissRequest = { showQualityDialog = false },
                        title = { Text("Selecionar servidor / qualidade") },
                        text = {
                            LazyColumn(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                itemsIndexed(candidates) { idx, cand ->
                                    val selected = idx == currentCandidateIndex
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            showQualityDialog = false
                                            switchCandidate(idx)
                                        },
                                    ) {
                                        Text(
                                            text = if (selected) "● ${cand.label}" else cand.label,
                                            modifier = Modifier.padding(12.dp),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis,
                                        )
                                    }
                                }
                            }
                        },
                        confirmButton = {
                            TextButton(onClick = { showQualityDialog = false }) { Text("Fechar") }
                        },
                    )
                }

                if (showAudioDialog) {
                    AlertDialog(
                        onDismissRequest = { showAudioDialog = false },
                        title = { Text("Faixa de áudio") },
                        text = {
                            if (availableAudioTracks.isEmpty()) {
                                Text("Nenhuma faixa de áudio alternativa disponível.")
                            } else {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    availableAudioTracks.forEach { tr ->
                                        Surface(
                                            shape = RoundedCornerShape(10.dp),
                                            color = if (tr.selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                            modifier = Modifier.fillMaxWidth().clickable {
                                                runCatching { mpv.setPropertyString("aid", tr.id.toString()) }
                                                showAudioDialog = false
                                                refreshTrackLists()
                                            },
                                        ) {
                                            Text(
                                                "${if (tr.selected) "● " else ""}${tr.title.ifBlank { "Áudio #${tr.id}" }}${if (tr.lang.isNotBlank()) " (${tr.lang})" else ""}",
                                                modifier = Modifier.padding(12.dp),
                                            )
                                        }
                                    }
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { showAudioDialog = false }) { Text("Fechar") } },
                    )
                }

                if (showSubsDialog) {
                    AlertDialog(
                        onDismissRequest = { showSubsDialog = false },
                        title = { Text("Legendas") },
                        text = {
                            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Surface(
                                    shape = RoundedCornerShape(10.dp),
                                    color = MaterialTheme.colorScheme.surfaceContainerHigh,
                                    modifier = Modifier.fillMaxWidth().clickable {
                                        runCatching { mpv.setPropertyString("sid", "no") }
                                        showSubsDialog = false
                                        refreshTrackLists()
                                    },
                                ) {
                                    Text("Desativar legendas", modifier = Modifier.padding(12.dp))
                                }
                                availableSubTracks.forEach { tr ->
                                    Surface(
                                        shape = RoundedCornerShape(10.dp),
                                        color = if (tr.selected) MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceContainerHigh,
                                        modifier = Modifier.fillMaxWidth().clickable {
                                            runCatching { mpv.setPropertyString("sid", tr.id.toString()) }
                                            showSubsDialog = false
                                            refreshTrackLists()
                                        },
                                    ) {
                                        Text(
                                            "${if (tr.selected) "● " else ""}${tr.title.ifBlank { "Legenda #${tr.id}" }}${if (tr.lang.isNotBlank()) " (${tr.lang})" else ""}",
                                            modifier = Modifier.padding(12.dp),
                                        )
                                    }
                                }
                            }
                        },
                        confirmButton = { TextButton(onClick = { showSubsDialog = false }) { Text("Fechar") } },
                    )
                }
            }
        }
    }

    private fun ensureMpvCaBundle() {
        runCatching {
            val mpvDir = File(filesDir, MpvConfig.MPV_DIR)
            val caFile = File(mpvDir, "cacert.pem")
            if (!caFile.exists() || caFile.length() < 1024L) {
                Log.i(TAG, "NOX_EXT_STREAM_PLAYBACK extracting_mpv_config_for_cacert")
                Injekt.get<MpvConfig>().copyFiles()
            }
        }.onFailure { err ->
            Log.w(TAG, "NOX_EXT_STREAM_PLAYBACK mpv_config_copy_failed=${err.message}")
        }
    }

    private fun applyCutoutAndImmersive() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            window.attributes = window.attributes.apply {
                layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES
            }
        }
        val controller = WindowCompat.getInsetsController(window, window.decorView)
        controller.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
        controller.hide(WindowInsetsCompat.Type.systemBars())
    }

    private fun issueLoad(url: String, headersJson: String, subsJson: String) {
        if (url.isBlank() || isDestroying) return
        loadIssued = true
        startedAtMs = SystemClock.elapsedRealtime()
        fileLoadedAtMs = 0L
        firstFrameLogged = false
        hwFallbackAttempted = false
        lastMpvError = ""
        isBuffering = true
        loadingStage = "Conectando ao servidor..."
        errorText = null
        runCatching {
            applyStreamHeaders(headersJson)
            val lavfOpts = ExternalStreamPlayerPolicy.buildDemuxerLavfOptions(url)
            runCatching { mpv.setPropertyString("demuxer-lavf-o", lavfOpts) }
                .onFailure { runCatching { mpv.setOptionString("demuxer-lavf-o", lavfOpts) } }
            mpv.setPropertyString("vo", activeVo)
            mpv.setPropertyString("vid", "auto")
            mpv.setPropertyString("aid", "auto")
            mpv.setPropertyString("sid", "auto")
            mpv.setPropertyBoolean("pause", false)
            mpv.command("loadfile", url, "replace", "0", "pause=no")
            applySubtitles(subsJson)
            Log.i(TAG, "NOX_EXT_STREAM_PLAYBACK load_issued label='$activeLabel' url='$url'")
        }.onFailure { err ->
            errorText = ExternalStreamPlayerPolicy.classifyPlaybackError(err.message.orEmpty())
            isBuffering = false
            controlsVisible = true
            Log.e(TAG, "NOX_EXT_STREAM_PLAYBACK load_error=${err.message}", err)
        }
    }

    private fun retryCurrentStream() {
        triedCandidateIndices.clear()
        loadIssued = false
        issueLoad(activeUrl, activeHeadersJson, activeSubsJson)
    }

    private fun findNextUntriedCandidate(): Int? {
        if (candidates.size <= 1) return null
        val visited = triedCandidateIndices + currentCandidateIndex
        return candidates.indices.firstOrNull { it !in visited && candidates[it].url.isNotBlank() }
    }

    private fun switchCandidate(index: Int, autoFailover: Boolean = false) {
        val cand = candidates.getOrNull(index) ?: return
        if (!autoFailover) {
            triedCandidateIndices.clear()
            runCatching {
                Injekt.get<NoxGamificationManager>().recordMetric(
                    metricKey = "stream_server_switched",
                    eventKey = "srv_switch:${streamKey}:$index",
                    delta = 1,
                )
            }
        }
        currentCandidateIndex = index
        activeUrl = cand.url
        activeLabel = cand.label
        activeHeadersJson = if (cand.headers.isNotEmpty()) runCatching { jsonCodec.encodeToString(cand.headers) }.getOrDefault("") else ""
        activeSubsJson = if (cand.subtitles.isNotEmpty()) runCatching { jsonCodec.encodeToString(cand.subtitles) }.getOrDefault("") else ""
        pendingSeekSec = positionSec.coerceAtLeast(0.0)
        loadIssued = false
        issueLoad(activeUrl, activeHeadersJson, activeSubsJson)
    }

    private fun refreshTrackLists() {
        runCatching {
            val count = mpv.getPropertyInt("track-list/count") ?: 0
            val audios = mutableListOf<PlayerTrackInfo>()
            val subs = mutableListOf<PlayerTrackInfo>()
            for (i in 0 until count) {
                val type = mpv.getPropertyString("track-list/$i/type").orEmpty()
                val id = mpv.getPropertyInt("track-list/$i/id") ?: continue
                val title = mpv.getPropertyString("track-list/$i/title").orEmpty()
                val lang = mpv.getPropertyString("track-list/$i/lang").orEmpty()
                val sel = mpv.getPropertyBoolean("track-list/$i/selected") ?: false
                when (type) {
                    "audio" -> audios.add(PlayerTrackInfo(id, type, title, lang, sel))
                    "sub" -> subs.add(PlayerTrackInfo(id, type, title, lang, sel))
                }
            }
            availableAudioTracks = audios
            availableSubTracks = subs
        }
    }

    private fun parseCandidates(
        streamsJson: String,
        fallbackUrl: String,
        fallbackTitle: String,
        fallbackHeadersJson: String,
        fallbackSubsJson: String,
    ): List<StreamCandidate> {
        val parsed = if (streamsJson.isNotBlank()) {
            runCatching { jsonCodec.decodeFromString<List<StreamCandidate>>(streamsJson) }
                .getOrDefault(emptyList())
                .filter { it.url.startsWith("http://") || it.url.startsWith("https://") }
        } else {
            emptyList()
        }
        if (parsed.isNotEmpty()) return parsed
        if (fallbackUrl.isBlank()) return emptyList()
        val hdrs = runCatching { jsonCodec.decodeFromString<Map<String, String>>(fallbackHeadersJson) }.getOrDefault(emptyMap())
        val subs = runCatching { jsonCodec.decodeFromString<List<String>>(fallbackSubsJson) }.getOrDefault(emptyList())
        return listOf(StreamCandidate(url = fallbackUrl, label = fallbackTitle, headers = hdrs, subtitles = subs))
    }

    private fun loadSavedPosition(key: String): Double {
        if (key.isBlank()) return 0.0
        val prefs = getSharedPreferences(PROGRESS_PREFS, Context.MODE_PRIVATE)
        return prefs.getFloat(key, 0f).toDouble()
    }

    private fun savePosition(key: String, posSec: Double, durSec: Double) {
        if (key.isBlank() || durSec <= 10.0) return
        val next = ExternalStreamPlayerPolicy.computeNextResumePosition(posSec, durSec)
        val prefs = getSharedPreferences(PROGRESS_PREFS, Context.MODE_PRIVATE)
        prefs.edit()
            .putFloat(key, next.toFloat())
            .putFloat("${key}${DUR_SUFFIX}", if (next > 0.0) durSec.toFloat() else 0f)
            .apply()
    }

    private fun applyStreamHeaders(headersJson: String) {
        if (headersJson.isBlank()) return
        val obj: JsonObject = runCatching { jsonCodec.parseToJsonElement(headersJson).jsonObject }.getOrNull() ?: return
        val extra = mutableListOf<String>()
        obj.forEach { (k, v) ->
            val valStr = v.jsonPrimitive.contentOrNull?.trim().orEmpty()
            if (valStr.isBlank()) return@forEach
            when (k.lowercase(Locale.ROOT)) {
                "user-agent" -> runCatching { mpv.setOptionString("user-agent", valStr) }
                "referer", "referrer" -> runCatching { mpv.setOptionString("referrer", valStr) }
                else -> extra.add("$k: $valStr")
            }
        }
        if (extra.isNotEmpty()) {
            runCatching { mpv.setOptionString("http-header-fields", extra.joinToString(",")) }
        }
    }

    private fun applySubtitles(subsJson: String) {
        if (subsJson.isBlank()) return
        val arr = runCatching { jsonCodec.parseToJsonElement(subsJson).jsonArray }.getOrNull() ?: return
        arr.forEachIndexed { idx, el ->
            val u = el.jsonPrimitive.contentOrNull?.trim().orEmpty()
            if (u.startsWith("http://") || u.startsWith("https://")) {
                runCatching { mpv.command("sub-add", u, if (idx == 0) "select" else "auto") }
            }
        }
    }

    private fun formatTime(sec: Double): String {
        val total = sec.toInt().coerceAtLeast(0)
        val h = total / 3600
        val m = (total % 3600) / 60
        val s = total % 60
        return if (h > 0) "%d:%02d:%02d".format(h, m, s) else "%02d:%02d".format(m, s)
    }

    // MPV.EventObserver callbacks
    override fun eventProperty(property: String) {}

    override fun eventProperty(property: String, value: Long) {
        if (property == "track-list/count") {
            refreshTrackLists()
        }
    }

    override fun eventProperty(property: String, value: Boolean) {
        if (property == "paused-for-cache" && firstFrameLogged) {
            isBuffering = value
            if (value) loadingStage = "Armazenando em buffer..."
        }
    }

    override fun eventProperty(property: String, value: String) {
        if (property == "hwdec-current" && value.isNotBlank()) {
            activeHwdec = value
        }
    }

    override fun eventProperty(property: String, value: Double) {}

    override fun eventProperty(property: String, value: MPVNode) {}

    override fun event(eventId: Int, data: MPVNode) {
        when (eventId) {
            MPV.mpvEvent.MPV_EVENT_START_FILE -> {
                loadingStage = "Abrindo stream..."
            }
            MPV.mpvEvent.MPV_EVENT_FILE_LOADED -> {
                fileLoadedAtMs = SystemClock.elapsedRealtime()
                loadingStage = "Carregando vídeo e áudio..."
                runCatching { mpv.setPropertyBoolean("pause", userPaused) }
                refreshTrackLists()
            }
            MPV.mpvEvent.MPV_EVENT_PLAYBACK_RESTART -> {
                loadingStage = "Reproduzindo..."
            }
            MPV.mpvEvent.MPV_EVENT_END_FILE -> {
                val endReason = data.toString()
                if (!isDestroying && !firstFrameLogged && loadIssued) {
                    val nextIdx = findNextUntriedCandidate()
                    if (nextIdx != null) {
                        triedCandidateIndices.add(currentCandidateIndex)
                        runCatching {
                            Injekt.get<NoxGamificationManager>().recordMetric(
                                metricKey = "stream_auto_failover",
                                eventKey = "failover_ef:${streamKey}:$currentCandidateIndex->$nextIdx",
                                delta = 1,
                            )
                        }
                        loadingStage = "Servidor indisponível — tentando servidor ${nextIdx + 1}/${candidates.size}..."
                        Log.w(TAG, "NOX_EXT_STREAM_PLAYBACK auto_failover_end_file from=$currentCandidateIndex to=$nextIdx total=${candidates.size}")
                        switchCandidate(nextIdx, autoFailover = true)
                    } else {
                        val msg = lastMpvError.ifBlank { endReason }
                        errorText = ExternalStreamPlayerPolicy.classifyPlaybackError(msg)
                        isBuffering = false
                        controlsVisible = true
                        Log.e(TAG, "NOX_EXT_STREAM_PLAYBACK end_file_before_frame reason='$msg'")
                    }
                }
            }
        }
    }

    override fun logMessage(prefix: String, level: Int, text: String) {
        if (level <= MPV.mpvLogLevel.MPV_LOG_LEVEL_ERROR && text.isNotBlank()) {
            val trimmed = text.trim()
            if (!trimmed.contains("Property not found", ignoreCase = true)) {
                lastMpvError = trimmed
                Log.w(TAG, "NOX_EXT_STREAM_MPV_ERR [$prefix] $trimmed")
            }
        }
    }

    private fun releasePlayerAsync() {
        if (!closeOnce.compareAndSet(false, true)) return
        isDestroying = true
        savePosition(streamKey, positionSec, durationSec)
        playerView.isExiting = true
        val latch = CountDownLatch(1)
        activeCloseLatch.set(latch)
        mpvTeardownExecutor.execute {
            try {
                runCatching { mpv.removeLogObserver(this) }
                runCatching { mpv.removeObserver(this) }
                runCatching { mpv.setPropertyBoolean("pause", true) }
                runCatching { mpv.command("stop") }
                runCatching { mpv.setPropertyString("vo", "null") }
                runCatching { mpv.close() }
            } finally {
                latch.countDown()
                activeCloseLatch.compareAndSet(latch, null)
            }
        }
    }

    private fun updateDiscordStreamingPresence(exiting: Boolean) {
        runCatching {
            val manager = Injekt.get<eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager>()
            val isIncognito = Injekt.get<eu.kanade.domain.base.BasePreferences>().incognitoMode.get()
            if (exiting) {
                manager.restoreLastNavigationPresence(isIncognito = isIncognito)
                return@runCatching
            }
            manager.updateStreamingPresence(
                title = streamTitle,
                episodeLabel = activeLabel.ifBlank { "Streaming" },
                positionMs = (positionSec * 1000.0).toLong().coerceAtLeast(0L),
                durationMs = (durationSec * 1000.0).toLong().coerceAtLeast(0L),
                isPaused = isPaused,
                coverUrl = intent.getStringExtra(EXTRA_COVER_URL)?.takeIf { it.isNotBlank() },
                sourceName = intent.getStringExtra(EXTRA_SOURCE_NAME)?.takeIf { it.isNotBlank() },
                isLocalOrPrivate = activeUrl.startsWith("file://") || activeUrl.startsWith("content://"),
                isIncognito = isIncognito,
            )
        }
    }

    override fun onResume() {
        super.onResume()
        applyCutoutAndImmersive()
        if (firstFrameLogged) updateDiscordStreamingPresence(exiting = false)
    }

    override fun onStop() {
        savePosition(streamKey, positionSec, durationSec)
        if (isFinishing) {
            updateDiscordStreamingPresence(exiting = true)
            releasePlayerAsync()
        }
        super.onStop()
    }

    override fun finish() {
        runCatching { requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        updateDiscordStreamingPresence(exiting = true)
        super.finish()
    }

    override fun onDestroy() {
        runCatching { requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED }
        updateDiscordStreamingPresence(exiting = true)
        releasePlayerAsync()
        super.onDestroy()
    }

    companion object {
        private val mpvTeardownExecutor = Executors.newSingleThreadExecutor { r ->
            Thread(r, "nox-ext-mpv-close").apply { isDaemon = true }
        }
        private val activeCloseLatch = AtomicReference<CountDownLatch?>(null)
        private const val TAG = "ExternalStreamPlayer"
        private const val PROGRESS_PREFS = "nox_external_stream_progress"
        private const val DUR_SUFFIX = "__dur"
        private const val EXTRA_URL = "extra_url"

        fun loadSavedProgress(context: Context, key: String): Pair<Double, Double> {
            if (key.isBlank()) return 0.0 to 0.0
            val prefs = context.applicationContext.getSharedPreferences(PROGRESS_PREFS, Context.MODE_PRIVATE)
            val pos = prefs.getFloat(key, 0f).toDouble().coerceAtLeast(0.0)
            val dur = prefs.getFloat("${key}${DUR_SUFFIX}", 0f).toDouble().coerceAtLeast(0.0)
            return pos to dur
        }
        private const val EXTRA_TITLE = "extra_title"
        private const val EXTRA_HEADERS_JSON = "extra_headers_json"
        private const val EXTRA_SUBTITLES_JSON = "extra_subtitles_json"
        private const val EXTRA_STREAMS_JSON = "extra_streams_json"
        private const val EXTRA_STREAM_KEY = "extra_stream_key"
        private const val EXTRA_COVER_URL = "extra_cover_url"
        private const val EXTRA_SOURCE_NAME = "extra_source_name"

        fun newIntent(
            context: Context,
            url: String,
            title: String,
            headers: Map<String, String> = emptyMap(),
            subtitles: List<String> = emptyList(),
            candidates: List<StreamCandidate> = emptyList(),
            streamKey: String = "",
            coverUrl: String? = null,
            sourceName: String? = null,
        ): Intent = Intent(context, ExternalStreamPlayerActivity::class.java).apply {
            putExtra(EXTRA_URL, url)
            putExtra(EXTRA_TITLE, ExternalStreamPlayerPolicy.dedupePlayerTitle(title))
            if (headers.isNotEmpty()) putExtra(EXTRA_HEADERS_JSON, Json.encodeToString(headers))
            if (subtitles.isNotEmpty()) putExtra(EXTRA_SUBTITLES_JSON, Json.encodeToString(subtitles))
            if (candidates.isNotEmpty()) putExtra(EXTRA_STREAMS_JSON, Json.encodeToString(candidates))
            if (streamKey.isNotBlank()) putExtra(EXTRA_STREAM_KEY, streamKey)
            if (!coverUrl.isNullOrBlank()) putExtra(EXTRA_COVER_URL, coverUrl)
            if (!sourceName.isNullOrBlank()) putExtra(EXTRA_SOURCE_NAME, sourceName)
        }
    }
}
