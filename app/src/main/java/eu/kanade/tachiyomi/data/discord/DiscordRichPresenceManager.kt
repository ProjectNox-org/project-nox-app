// Adapted for Project Nox Discord Rich Presence management.
package eu.kanade.tachiyomi.data.discord

import android.content.Context
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import tachiyomi.core.common.i18n.stringResource as ctxStringResource
import tachiyomi.domain.discord.DiscordPreferences
import tachiyomi.i18n.MR
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.util.Locale
import java.util.concurrent.TimeUnit
import tachiyomi.i18n.discord_status_active_as
import tachiyomi.i18n.discord_status_inactive
import tachiyomi.i18n.discord_status_local_preview
import tachiyomi.i18n.discord_status_nsfw_shield

enum class DiscordMediaType {
    MANGA,
    ANIME,
    NOVEL,
    STREAMING,
    NAVIGATION,
}

enum class DiscordPresenceStyle {
    NOX_SIGNATURE,
    COMPACT,
    MINIMAL,
    ;

    companion object {
        fun fromPref(raw: String): DiscordPresenceStyle =
            entries.firstOrNull { it.name.equals(raw.trim(), ignoreCase = true) } ?: NOX_SIGNATURE
    }
}

enum class DiscordAppScreen(
    val actionLabel: String,
    val contextLabel: String,
    val displayName: String = contextLabel,
) {
    MAIN_MENU("Navegando", "Menu principal"),
    LIBRARY("Navegando", "Biblioteca"),
    LIBRARY_MANGA("Navegando", "Biblioteca de mangás"),
    LIBRARY_ANIME("Navegando", "Biblioteca de animes"),
    LIBRARY_NOVEL("Navegando", "Biblioteca de novels"),
    UPDATES("Navegando", "Atualizações"),
    HISTORY("Navegando", "Histórico"),
    FEED("Navegando", "Feed"),
    BROWSE("Navegando", "Explorar"),
    BROWSE_SOURCES("Navegando", "Fontes"),
    EXTENSIONS("Navegando", "Extensões"),
    BROWSE_MANGA_EXTENSIONS("Navegando", "Extensões de mangás"),
    BROWSE_ANIME_EXTENSIONS("Navegando", "Extensões de animes"),
    BROWSE_NOVEL_EXTENSIONS("Navegando", "Extensões de novels"),
    DOWNLOADS("Navegando", "Downloads"),
    SETTINGS("Navegando", "Configurações"),
    MORE("Navegando", "Menu principal"),
    PROFILE_SHOWCASE("Explorando", "Perfil e Conquistas"),
    WORK_DETAILS("Explorando", "Detalhes da obra"),
    BROWSE_SOURCE("Explorando", "Catálogo da fonte"),
}

data class DiscordActivitySnapshot(
    val active: Boolean,
    val suppressedReason: String? = null,
    val mediaType: DiscordMediaType? = null,
    val applicationId: String = "",
    val details: String = "",
    val state: String = "",
    val largeImageKeyOrUrl: String = DiscordCoverFraming.NOX_LOGO_ASSET_KEY,
    val largeImageText: String = "Project Nox",
    val smallImageKey: String = "nox_logo",
    val startTimestampMs: Long? = null,
    val endTimestampMs: Long? = null,
    val isPaused: Boolean = false,
    val progressPercent: Float? = null,
    val coverMode: DiscordCoverMode = DiscordCoverMode.NOX_LOGO_FALLBACK,
    val rawCoverUrl: String? = null,
    val dispatchStatus: String = "Inativo",
    val presenceStyle: DiscordPresenceStyle = DiscordPresenceStyle.NOX_SIGNATURE,
    val nsfwVerdict: DiscordNsfwVerdict? = null,
    val nsfwProtectionMode: DiscordNsfwProtectionMode? = null,
)

/**
 * Coordinates Discord Rich Presence snapshots and live Gateway delivery across
 * Manga, Anime (with frozen pause timer), Novel (with real reading progress),
 * and global app navigation, enforcing privacy, NSFW, incognito, and debouncing rules.
 */
class DiscordRichPresenceManager(
    private val preferences: DiscordPreferences,
    private val clockMs: () -> Long = System::currentTimeMillis,
    private val appContext: Context? = null,
) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val httpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(6, TimeUnit.SECONDS)
            .readTimeout(8, TimeUnit.SECONDS)
            .build()
    }

    private val _state = MutableStateFlow(DiscordActivitySnapshot(active = false, suppressedReason = "idle"))
    val state: StateFlow<DiscordActivitySnapshot> = _state.asStateFlow()

    private var activeSessionStartMs: Long? = null
    private var lastSessionKey: String? = null
    private var lastMangaChapterKey: String? = null
    private var lastMangaDispatchMs: Long = 0L
    private var pendingMangaDispatchJob: Job? = null
    @Volatile
    private var pendingMangaSnapshot: DiscordActivitySnapshot? = null

    private var lastNavScreen: DiscordAppScreen? = null
    private var lastNavDispatchMs: Long = 0L
    private var pendingNavDispatchJob: Job? = null
    @Volatile
    private var pendingNavSnapshot: DiscordActivitySnapshot? = null
    @Volatile
    private var lastActiveSnapshot: DiscordActivitySnapshot? = null
    private val cachedCategoriesByWorkId = java.util.concurrent.ConcurrentHashMap<Long, List<String>>()
    private val categoryFetchInFlight = java.util.concurrent.ConcurrentHashMap.newKeySet<Long>()

    init {
        hasActiveInstance = true
    }

    @Volatile
    var dispatchExecutionCount: Int = 0
        private set

    fun resolveWorkCategoriesAsync(workId: Long): List<String> {
        if (workId <= 0L) return emptyList()
        cachedCategoriesByWorkId[workId]?.let { return it }
        if (appContext != null && categoryFetchInFlight.add(workId)) {
            scope.launch {
                try {
                    val getCategories = uy.kohesive.injekt.Injekt.get<tachiyomi.domain.category.interactor.GetCategories>()
                    val names = getCategories.await(workId).map { it.name }.filter { it.isNotBlank() }
                    if (cachedCategoriesByWorkId.size >= MAX_CACHED_WORK_CATEGORIES) {
                        cachedCategoriesByWorkId.keys.firstOrNull()?.let { cachedCategoriesByWorkId.remove(it) }
                    }
                    cachedCategoriesByWorkId[workId] = names
                } catch (_: Throwable) {
                } finally {
                    categoryFetchInFlight.remove(workId)
                }
            }
        }
        return emptyList()
    }

    fun buildSafeMetadata(
        workId: Long? = null,
        title: String,
        genres: List<String> = emptyList(),
        description: String? = null,
        sourceName: String? = null,
        sourceIsNsfw: Boolean = false,
        categoryNames: List<String>? = null,
        explicitFlag: Boolean = false,
    ): DiscordContentMetadata {
        val cats = categoryNames ?: workId?.let(::resolveWorkCategoriesAsync).orEmpty()
        return DiscordContentMetadata(
            workId = workId,
            title = title,
            genres = genres,
            description = description,
            sourceName = sourceName,
            sourceIsNsfw = sourceIsNsfw,
            categoryNames = cats,
            explicitFlag = explicitFlag,
        )
    }

    private fun evaluateNsfwGate(
        title: String,
        isNsfw: Boolean,
        metadata: DiscordContentMetadata?,
    ): Pair<DiscordNsfwVerdict, DiscordNsfwProtectionMode> {
        val effectiveMeta = (metadata ?: DiscordContentMetadata(title = title, explicitFlag = isNsfw))
            .let { if (isNsfw && !it.explicitFlag) it.copy(explicitFlag = true) else it }
        val overrides = DiscordNsfwClassifier.loadOverrides(preferences)
        val verdict = DiscordNsfwClassifier.classify(effectiveMeta, overrides)
        val mode = DiscordNsfwClassifier.resolveProtectionMode(preferences)
        return verdict to mode
    }

    fun updateMangaPresence(
        title: String,
        chapterName: String,
        currentPage: Int,
        totalPages: Int,
        coverUrl: String?,
        isLocalOrPrivate: Boolean = false,
        isNsfw: Boolean = false,
        isIncognito: Boolean = false,
        metadata: DiscordContentMetadata? = null,
    ): DiscordActivitySnapshot {
        val (verdict, nsfwMode) = evaluateNsfwGate(title, isNsfw, metadata)
        val decision = checkCommonGates(DiscordMediaType.MANGA, verdict.isNsfw, isIncognito, nsfwMode)
        if (decision != null) return publishSuppressed(decision, verdict, nsfwMode)

        val now = ensureSessionTimer("manga:$title")
        val currentMs = clockMs()
        val chapterKey = "$title|$chapterName"
        val sameChapter = lastMangaChapterKey == chapterKey
        val elapsedSinceDispatch = currentMs - lastMangaDispatchMs
        val shouldDispatchNow = !sameChapter || lastMangaDispatchMs == 0L || elapsedSinceDispatch >= MANGA_DEBOUNCE_MS

        val genericSafeNsfw = verdict.isNsfw && nsfwMode == DiscordNsfwProtectionMode.GENERIC_SAFE
        val hideCoverForNsfw = verdict.isNsfw && nsfwMode != DiscordNsfwProtectionMode.OFF
        val style = DiscordPresenceStyle.fromPref(preferences.presenceStyle().get())

        val showTitle = preferences.showTitle().get()
        val showProgress = preferences.showProgress().get()
        val customMessage = preferences.discordCustomMessage().get().trim()
        val blockedPrivate = isLocalOrPrivate || DiscordCoverFraming.isTelegramPrivateUrl(coverUrl)
        val cover = DiscordCoverFraming.resolveCoverAsset(
            coverUrl = coverUrl,
            showCover = preferences.showCover().get() && !genericSafeNsfw,
            isLocalOrPrivate = blockedPrivate,
            isNsfw = verdict.isNsfw,
            hideNsfw = hideCoverForNsfw,
        )
        val safeTitle = when {
            genericSafeNsfw -> "Project Nox"
            customMessage.isNotBlank() -> customMessage
            showTitle && title.isNotBlank() -> title
            else -> "Leitura em andamento"
        }
        val safeState = when {
            genericSafeNsfw -> "Sessão privada"
            !showProgress -> "Lendo mangá"
            else -> {
                val useChapterTitles = preferences.useChapterTitles().get()
                val cleanChapter = if (useChapterTitles) chapterName.trim().ifBlank { "Capítulo" } else normalizeChapterLabel(chapterName, "Capítulo")
                val pageStr = if (totalPages > 0) "Pág. ${currentPage.coerceAtLeast(1)}/$totalPages" else "Pág. ${currentPage.coerceAtLeast(1)}"
                val base = "$cleanChapter · $pageStr"
                val srcName = metadata?.sourceName?.trim().orEmpty()
                if (preferences.showSource().get() && srcName.isNotBlank() && !verdict.isNsfw) "$base · $srcName" else base
            }
        }

        val showTimestamp = preferences.showTimestamp().get() && !genericSafeNsfw
        val rawSnapshot = DiscordActivitySnapshot(
            active = true,
            mediaType = DiscordMediaType.MANGA,
            applicationId = DiscordOAuthClient.resolveRpcApplicationId(preferences.applicationId().get()),
            details = safeTitle,
            state = safeState,
            largeImageKeyOrUrl = cover.assetKeyOrUrl,
            largeImageText = if (!genericSafeNsfw && showTitle && title.isNotBlank()) title else "Project Nox",
            smallImageKey = DiscordCoverFraming.NOX_LOGO_ASSET_KEY,
            startTimestampMs = if (showTimestamp) now else null,
            endTimestampMs = null,
            isPaused = false,
            coverMode = cover.mode,
            rawCoverUrl = coverUrl?.takeIf { cover.mode == DiscordCoverMode.REMOTE_COVER },
            presenceStyle = style,
            nsfwVerdict = verdict,
            nsfwProtectionMode = nsfwMode,
        )

        lastMangaChapterKey = chapterKey
        return if (shouldDispatchNow) {
            pendingMangaDispatchJob?.cancel()
            pendingMangaDispatchJob = null
            pendingMangaSnapshot = null
            lastMangaDispatchMs = currentMs
            publishSnapshot(rawSnapshot)
        } else {
            val remainingMs = (MANGA_DEBOUNCE_MS - elapsedSinceDispatch).coerceAtLeast(1L)
            val debounced = enrichDispatchStatus(rawSnapshot)
            pendingMangaSnapshot = debounced
            _state.value = debounced
            if (pendingMangaDispatchJob?.isActive != true) {
                pendingMangaDispatchJob = scope.launch {
                    delay(remainingMs)
                    val latest = pendingMangaSnapshot ?: return@launch
                    pendingMangaSnapshot = null
                    lastMangaDispatchMs = clockMs()
                    dispatchActivity(latest)
                }
            }
            debounced
        }
    }

    fun updateAnimePresence(
        title: String,
        episodeLabel: String,
        positionMs: Long,
        durationMs: Long,
        isPaused: Boolean,
        coverUrl: String?,
        isLocalOrPrivate: Boolean = false,
        isNsfw: Boolean = false,
        isIncognito: Boolean = false,
        metadata: DiscordContentMetadata? = null,
    ): DiscordActivitySnapshot {
        val (verdict, nsfwMode) = evaluateNsfwGate(title, isNsfw, metadata)
        val decision = checkCommonGates(DiscordMediaType.ANIME, verdict.isNsfw, isIncognito, nsfwMode)
        if (decision != null) return publishSuppressed(decision, verdict, nsfwMode)

        val now = clockMs()
        val genericSafeNsfw = verdict.isNsfw && nsfwMode == DiscordNsfwProtectionMode.GENERIC_SAFE
        val hideCoverForNsfw = verdict.isNsfw && nsfwMode != DiscordNsfwProtectionMode.OFF
        val style = DiscordPresenceStyle.fromPref(preferences.presenceStyle().get())

        val showTitle = preferences.showTitle().get()
        val showProgress = preferences.showProgress().get()
        val freezeOnPause = preferences.freezeTimerOnPause().get()
        val customMessage = preferences.discordCustomMessage().get().trim()
        val blockedPrivate = isLocalOrPrivate || DiscordCoverFraming.isTelegramPrivateUrl(coverUrl)
        val cover = DiscordCoverFraming.resolveCoverAsset(
            coverUrl = coverUrl,
            showCover = preferences.showCover().get() && !genericSafeNsfw,
            isLocalOrPrivate = blockedPrivate,
            isNsfw = verdict.isNsfw,
            hideNsfw = hideCoverForNsfw,
        )
        val safeTitle = when {
            genericSafeNsfw -> "Project Nox"
            customMessage.isNotBlank() -> customMessage
            showTitle && title.isNotBlank() -> title
            else -> "Assistindo anime"
        }
        val posText = formatDuration(positionMs)
        val durText = if (durationMs > 0L) formatDuration(durationMs) else "--:--"

        val showTimestamp = preferences.showTimestamp().get() && !genericSafeNsfw
        val pauseFrozen = (isPaused && freezeOnPause) || !showTimestamp
        val startTs: Long?
        val endTs: Long?
        if (pauseFrozen) {
            startTs = null
            endTs = null
        } else if (durationMs > 0L && positionMs >= 0L) {
            startTs = (now - positionMs).coerceAtLeast(0L)
            endTs = now + (durationMs - positionMs).coerceAtLeast(0L)
        } else {
            startTs = ensureSessionTimer("anime:$title:$episodeLabel")
            endTs = null
        }

        val cleanEpisode = normalizeEpisodeLabel(episodeLabel, "Episódio")
        val stateText = when {
            genericSafeNsfw -> "Sessão privada"
            !showProgress -> if (isPaused) "Pausado" else "Reproduzindo"
            isPaused -> "Pausado · $cleanEpisode · $posText/$durText"
            endTs != null -> cleanEpisode
            else -> cleanEpisode
        }

        return publishSnapshot(
            DiscordActivitySnapshot(
                active = true,
                mediaType = DiscordMediaType.ANIME,
                applicationId = DiscordOAuthClient.resolveRpcApplicationId(preferences.applicationId().get()),
                details = safeTitle,
                state = stateText,
                largeImageKeyOrUrl = cover.assetKeyOrUrl,
                largeImageText = if (!genericSafeNsfw && showTitle && title.isNotBlank()) title else "Project Nox",
                smallImageKey = DiscordCoverFraming.NOX_LOGO_ASSET_KEY,
                startTimestampMs = startTs,
                endTimestampMs = endTs,
                isPaused = isPaused,
                progressPercent = if (!genericSafeNsfw && durationMs > 0L) ((positionMs.toFloat() / durationMs) * 100f).coerceIn(0f, 100f) else null,
                coverMode = cover.mode,
                rawCoverUrl = coverUrl?.takeIf { cover.mode == DiscordCoverMode.REMOTE_COVER },
                presenceStyle = style,
                nsfwVerdict = verdict,
                nsfwProtectionMode = nsfwMode,
            ),
        )
    }

    fun updateStreamingPresence(
        title: String,
        episodeLabel: String,
        positionMs: Long,
        durationMs: Long,
        isPaused: Boolean,
        coverUrl: String?,
        sourceName: String? = null,
        isLocalOrPrivate: Boolean = false,
        isNsfw: Boolean = false,
        isIncognito: Boolean = false,
        metadata: DiscordContentMetadata? = null,
    ): DiscordActivitySnapshot {
        val (verdict, nsfwMode) = evaluateNsfwGate(title, isNsfw, metadata)
        val decision = checkCommonGates(DiscordMediaType.STREAMING, verdict.isNsfw, isIncognito, nsfwMode)
        if (decision != null) return publishSuppressed(decision, verdict, nsfwMode)

        val now = clockMs()
        val genericSafeNsfw = verdict.isNsfw && nsfwMode == DiscordNsfwProtectionMode.GENERIC_SAFE
        val hideCoverForNsfw = verdict.isNsfw && nsfwMode != DiscordNsfwProtectionMode.OFF
        val style = DiscordPresenceStyle.fromPref(preferences.presenceStyle().get())

        val showTitle = preferences.showTitle().get()
        val showProgress = preferences.showProgress().get()
        val freezeOnPause = preferences.freezeTimerOnPause().get()
        val customMessage = preferences.discordCustomMessage().get().trim()
        val blockedPrivate = isLocalOrPrivate || DiscordCoverFraming.isTelegramPrivateUrl(coverUrl)
        val cover = DiscordCoverFraming.resolveCoverAsset(
            coverUrl = coverUrl,
            showCover = preferences.showCover().get() && !genericSafeNsfw,
            isLocalOrPrivate = blockedPrivate,
            isNsfw = verdict.isNsfw,
            hideNsfw = hideCoverForNsfw,
        )
        val safeTitle = when {
            genericSafeNsfw -> "Project Nox"
            customMessage.isNotBlank() -> customMessage
            showTitle && title.isNotBlank() -> title
            else -> "Assistindo streaming"
        }
        val posText = formatDuration(positionMs)
        val durText = if (durationMs > 0L) formatDuration(durationMs) else "--:--"
        val showTimestamp = preferences.showTimestamp().get() && !genericSafeNsfw
        val pauseFrozen = (isPaused && freezeOnPause) || !showTimestamp
        val startTs: Long?
        val endTs: Long?
        if (pauseFrozen) {
            startTs = null
            endTs = null
        } else if (durationMs > 0L && positionMs >= 0L) {
            startTs = (now - positionMs).coerceAtLeast(0L)
            endTs = now + (durationMs - positionMs).coerceAtLeast(0L)
        } else {
            startTs = ensureSessionTimer("streaming:$title:$episodeLabel")
            endTs = null
        }
        val label = episodeLabel.trim().ifBlank { "Streaming" }
        val baseState = when {
            genericSafeNsfw -> "Sessão privada"
            !showProgress -> if (isPaused) "Pausado" else "Assistindo"
            isPaused -> "Pausado · $label · $posText/$durText"
            endTs != null -> label
            else -> label
        }
        val src = (sourceName ?: metadata?.sourceName)?.trim().orEmpty()
        val finalState = if (!genericSafeNsfw && preferences.showSource().get() && src.isNotBlank() && !verdict.isNsfw) {
            "$baseState · $src"
        } else {
            baseState
        }
        return publishSnapshot(
            DiscordActivitySnapshot(
                active = true,
                mediaType = DiscordMediaType.STREAMING,
                applicationId = DiscordOAuthClient.resolveRpcApplicationId(preferences.applicationId().get()),
                details = safeTitle,
                state = finalState,
                largeImageKeyOrUrl = cover.assetKeyOrUrl,
                largeImageText = if (!genericSafeNsfw && showTitle && title.isNotBlank()) title else "Project Nox",
                smallImageKey = DiscordCoverFraming.NOX_LOGO_ASSET_KEY,
                startTimestampMs = startTs,
                endTimestampMs = endTs,
                isPaused = isPaused,
                progressPercent = if (!genericSafeNsfw && durationMs > 0L) ((positionMs.toFloat() / durationMs) * 100f).coerceIn(0f, 100f) else null,
                coverMode = cover.mode,
                rawCoverUrl = coverUrl?.takeIf { cover.mode == DiscordCoverMode.REMOTE_COVER },
                presenceStyle = style,
                nsfwVerdict = verdict,
                nsfwProtectionMode = nsfwMode,
            ),
        )
    }

    fun updateNovelPresence(
        title: String,
        chapterName: String,
        progressPercent: Float,
        coverUrl: String?,
        isLocalOrPrivate: Boolean = false,
        isNsfw: Boolean = false,
        isIncognito: Boolean = false,
        metadata: DiscordContentMetadata? = null,
    ): DiscordActivitySnapshot {
        val (verdict, nsfwMode) = evaluateNsfwGate(title, isNsfw, metadata)
        val decision = checkCommonGates(DiscordMediaType.NOVEL, verdict.isNsfw, isIncognito, nsfwMode)
        if (decision != null) return publishSuppressed(decision, verdict, nsfwMode)

        val now = ensureSessionTimer("novel:$title")
        val genericSafeNsfw = verdict.isNsfw && nsfwMode == DiscordNsfwProtectionMode.GENERIC_SAFE
        val hideCoverForNsfw = verdict.isNsfw && nsfwMode != DiscordNsfwProtectionMode.OFF
        val style = DiscordPresenceStyle.fromPref(preferences.presenceStyle().get())

        val hasRealProgress = progressPercent.isFinite() && progressPercent >= 0f
        val clampedPct = if (hasRealProgress) progressPercent.coerceIn(0f, 100f) else null
        val showTitle = preferences.showTitle().get()
        val showProgress = preferences.showProgress().get()
        val customMessage = preferences.discordCustomMessage().get().trim()
        val blockedPrivate = isLocalOrPrivate || DiscordCoverFraming.isTelegramPrivateUrl(coverUrl)
        val cover = DiscordCoverFraming.resolveCoverAsset(
            coverUrl = coverUrl,
            showCover = preferences.showCover().get() && !genericSafeNsfw,
            isLocalOrPrivate = blockedPrivate,
            isNsfw = verdict.isNsfw,
            hideNsfw = hideCoverForNsfw,
        )
        val safeTitle = when {
            genericSafeNsfw -> "Project Nox"
            customMessage.isNotBlank() -> customMessage
            showTitle && title.isNotBlank() -> title
            else -> "Leitura em andamento"
        }
        val useChapterTitles = preferences.useChapterTitles().get()
        val cleanChapter = if (useChapterTitles) chapterName.trim().ifBlank { "Capítulo" } else normalizeChapterLabel(chapterName, "Capítulo")
        val srcName = metadata?.sourceName?.trim().orEmpty()
        val safeState = when {
            genericSafeNsfw -> "Sessão privada"
            !showProgress -> "Lendo novel"
            clampedPct != null -> {
                val rounded = kotlin.math.round(clampedPct).toInt().coerceIn(0, 100)
                val pctLabel = if (kotlin.math.abs(clampedPct - rounded) < 0.05f) {
                    "$rounded%"
                } else {
                    String.format(Locale.US, "%.1f%%", clampedPct)
                }
                val base = "$cleanChapter · $pctLabel"
                if (preferences.showSource().get() && srcName.isNotBlank() && !verdict.isNsfw) "$base · $srcName" else base
            }
            else -> if (preferences.showSource().get() && srcName.isNotBlank() && !verdict.isNsfw) "$cleanChapter · $srcName" else cleanChapter
        }

        val showTimestamp = preferences.showTimestamp().get() && !genericSafeNsfw
        return publishSnapshot(
            DiscordActivitySnapshot(
                active = true,
                mediaType = DiscordMediaType.NOVEL,
                applicationId = DiscordOAuthClient.resolveRpcApplicationId(preferences.applicationId().get()),
                details = safeTitle,
                state = safeState,
                largeImageKeyOrUrl = cover.assetKeyOrUrl,
                largeImageText = if (!genericSafeNsfw && showTitle && title.isNotBlank()) title else "Project Nox",
                smallImageKey = DiscordCoverFraming.NOX_LOGO_ASSET_KEY,
                startTimestampMs = if (showTimestamp) now else null,
                endTimestampMs = null,
                isPaused = false,
                progressPercent = if (genericSafeNsfw) null else clampedPct,
                coverMode = cover.mode,
                rawCoverUrl = coverUrl?.takeIf { cover.mode == DiscordCoverMode.REMOTE_COVER },
                presenceStyle = style,
                nsfwVerdict = verdict,
                nsfwProtectionMode = nsfwMode,
            ),
        )
    }

    fun updateCustomNavigationPresence(
        actionLabel: String,
        contextLabel: String,
        isIncognito: Boolean = false,
        smallLabel: String = "Project Nox",
        screen: DiscordAppScreen = DiscordAppScreen.BROWSE_SOURCE,
    ): DiscordActivitySnapshot {
        val decision = checkCommonGates(DiscordMediaType.NAVIGATION, isNsfw = false, isIncognito = isIncognito)
        if (decision != null) return publishSuppressed(decision)

        val currentMs = clockMs()
        val sessionStart = ensureSessionTimer("app:navigation")
        val showTimestamp = preferences.showTimestamp().get()
        val customMessage = preferences.discordCustomMessage().get().trim()
        val sameKey = lastNavScreen == screen && _state.value.state == contextLabel
        val elapsed = currentMs - lastNavDispatchMs
        val shouldDispatchNow = lastNavDispatchMs == 0L || elapsed >= NAV_DEBOUNCE_MS || sameKey
        val style = DiscordPresenceStyle.fromPref(preferences.presenceStyle().get())

        val rawSnapshot = DiscordActivitySnapshot(
            active = true,
            mediaType = DiscordMediaType.NAVIGATION,
            applicationId = DiscordOAuthClient.resolveRpcApplicationId(preferences.applicationId().get()),
            details = customMessage.ifBlank { actionLabel },
            state = contextLabel.ifBlank { smallLabel },
            largeImageKeyOrUrl = DiscordCoverFraming.NOX_LOGO_ASSET_KEY,
            largeImageText = smallLabel,
            smallImageKey = "",
            startTimestampMs = if (showTimestamp) sessionStart else null,
            endTimestampMs = null,
            isPaused = false,
            coverMode = DiscordCoverMode.NOX_LOGO_FALLBACK,
            presenceStyle = style,
        )
        return if (shouldDispatchNow) {
            pendingNavDispatchJob?.cancel()
            pendingNavDispatchJob = null
            pendingNavSnapshot = null
            lastNavScreen = screen
            lastNavDispatchMs = currentMs
            publishSnapshot(rawSnapshot)
        } else {
            val debounced = enrichDispatchStatus(rawSnapshot)
            pendingNavSnapshot = debounced
            _state.value = debounced
            debounced
        }
    }

    fun updateAppNavigationPresence(
        screen: DiscordAppScreen,
        isIncognito: Boolean = false,
    ): DiscordActivitySnapshot {
        val decision = checkCommonGates(DiscordMediaType.NAVIGATION, isNsfw = false, isIncognito = isIncognito)
        if (decision != null) return publishSuppressed(decision)

        val currentMs = clockMs()
        val sessionStart = ensureSessionTimer("app:navigation")
        val showTimestamp = preferences.showTimestamp().get()
        val customMessage = preferences.discordCustomMessage().get().trim()
        val sameScreen = lastNavScreen == screen
        val elapsed = currentMs - lastNavDispatchMs
        val shouldDispatchNow = lastNavDispatchMs == 0L || elapsed >= NAV_DEBOUNCE_MS || sameScreen
        val style = DiscordPresenceStyle.fromPref(preferences.presenceStyle().get())

        val rawSnapshot = DiscordActivitySnapshot(
            active = true,
            mediaType = DiscordMediaType.NAVIGATION,
            applicationId = DiscordOAuthClient.resolveRpcApplicationId(preferences.applicationId().get()),
            details = customMessage.ifBlank { screen.actionLabel },
            state = screen.contextLabel,
            largeImageKeyOrUrl = DiscordCoverFraming.NOX_LOGO_ASSET_KEY,
            largeImageText = "Project Nox",
            smallImageKey = "",
            startTimestampMs = if (showTimestamp) sessionStart else null,
            endTimestampMs = null,
            isPaused = false,
            coverMode = DiscordCoverMode.NOX_LOGO_FALLBACK,
            presenceStyle = style,
        )

        lastNavScreen = screen
        return if (shouldDispatchNow) {
            pendingNavDispatchJob?.cancel()
            pendingNavDispatchJob = null
            pendingNavSnapshot = null
            lastNavDispatchMs = currentMs
            publishSnapshot(rawSnapshot)
        } else {
            val remainingMs = (NAV_DEBOUNCE_MS - elapsed).coerceAtLeast(1L)
            val debounced = enrichDispatchStatus(rawSnapshot)
            pendingNavSnapshot = debounced
            _state.value = debounced
            if (pendingNavDispatchJob?.isActive != true) {
                pendingNavDispatchJob = scope.launch {
                    delay(remainingMs)
                    val latest = pendingNavSnapshot ?: return@launch
                    pendingNavSnapshot = null
                    lastNavDispatchMs = clockMs()
                    dispatchActivity(latest)
                }
            }
            debounced
        }
    }

    fun restoreLastNavigationPresence(isIncognito: Boolean = false): DiscordActivitySnapshot {
        val target = lastNavScreen ?: DiscordAppScreen.LIBRARY
        // Force immediate replacement of any reader cover with navigation logo
        lastNavDispatchMs = 0L
        return updateAppNavigationPresence(target, isIncognito = isIncognito)
    }

    fun restoreActiveOrNavigationPresence(isIncognito: Boolean = false): DiscordActivitySnapshot {
        if (!preferences.enabled().get()) return publishSuppressed("disabled")
        if (isIncognito && preferences.hideInIncognito().get()) return publishSuppressed("incognito_hidden")
        val cached = lastActiveSnapshot
        if (cached != null && cached.active) {
            return publishSnapshot(cached)
        }
        return restoreLastNavigationPresence(isIncognito = isIncognito)
    }

    fun clearPresence() {
        pendingMangaDispatchJob?.cancel()
        pendingMangaDispatchJob = null
        pendingMangaSnapshot = null
        pendingNavDispatchJob?.cancel()
        pendingNavDispatchJob = null
        pendingNavSnapshot = null
        lastActiveSnapshot = null
        activeSessionStartMs = null
        lastSessionKey = null
        appContext?.let { DiscordRpcService.clearActivity(it) }
        publishSuppressed("cleared")
    }

    fun clearTransientCaches() {
        cachedCategoriesByWorkId.clear()
        categoryFetchInFlight.clear()
    }

    private fun checkCommonGates(
        type: DiscordMediaType,
        isNsfw: Boolean,
        isIncognito: Boolean,
        nsfwMode: DiscordNsfwProtectionMode = DiscordNsfwClassifier.resolveProtectionMode(preferences),
    ): String? {
        if (!preferences.enabled().get()) return "disabled"
        val mediaAllowed = when (type) {
            DiscordMediaType.MANGA -> preferences.showManga().get()
            DiscordMediaType.ANIME -> preferences.showAnime().get()
            DiscordMediaType.NOVEL -> preferences.showNovel().get()
            DiscordMediaType.STREAMING -> preferences.showStreaming().get()
            DiscordMediaType.NAVIGATION -> preferences.showAppNavigation().get()
        }
        if (!mediaAllowed) return "media_type_disabled"
        if (isIncognito && preferences.hideInIncognito().get()) return "incognito_hidden"
        if (isNsfw && nsfwMode == DiscordNsfwProtectionMode.HIDE_COMPLETELY) return "nsfw_hidden"
        return null
    }

    private fun ensureSessionTimer(key: String): Long {
        if (lastSessionKey != key || activeSessionStartMs == null) {
            lastSessionKey = key
            activeSessionStartMs = clockMs()
        }
        return activeSessionStartMs!!
    }

    private fun publishSuppressed(
        reason: String,
        verdict: DiscordNsfwVerdict? = null,
        nsfwMode: DiscordNsfwProtectionMode? = null,
    ): DiscordActivitySnapshot {
        val cleared = DiscordActivitySnapshot(
            active = false,
            suppressedReason = reason,
            applicationId = preferences.applicationId().get().trim(),
            dispatchStatus = if (reason == "nsfw_hidden") {
                appContext?.ctxStringResource(MR.strings.discord_status_nsfw_shield) ?: "Protected by NSFW Shield"
            } else {
                appContext?.ctxStringResource(MR.strings.discord_status_inactive) ?: "Inactive"
            },
            nsfwVerdict = verdict,
            nsfwProtectionMode = nsfwMode,
        )
        _state.value = cleared
        dispatchActivity(cleared)
        return cleared
    }

    private fun enrichDispatchStatus(snapshot: DiscordActivitySnapshot): DiscordActivitySnapshot {
        val activeAccount = DiscordAccountStore.getActiveAccount(preferences)
        val status = when {
            !snapshot.active -> appContext?.ctxStringResource(MR.strings.discord_status_inactive) ?: "Inactive"
            activeAccount != null && appContext != null -> {
                val live = DiscordRpcService.liveStatus.value
                when (live.gatewayStatus) {
                    DiscordGatewayStatus.READY -> {
                        val base = appContext.ctxStringResource(MR.strings.discord_status_active_as, activeAccount.displayLabel)
                        if (live.lastPublishedAtMs > 0L) "$base · Atividade publicada" else "$base · Conectado"
                    }
                    DiscordGatewayStatus.CONNECTING ->
                        "Conectando como ${activeAccount.displayLabel}..."
                    DiscordGatewayStatus.RECONNECTING ->
                        "Reconectando ao Discord (${live.lastError ?: "aguardando"})"
                    DiscordGatewayStatus.AUTH_REJECTED ->
                        "Erro de autenticação Discord (${live.lastError ?: "4004"}) — reconecte"
                    DiscordGatewayStatus.ERROR ->
                        "Discord indisponível (${live.lastError ?: "erro"})"
                    DiscordGatewayStatus.DISCONNECTED ->
                        "Desconectado (${activeAccount.displayLabel})"
                }
            }
            activeAccount != null -> appContext?.ctxStringResource(MR.strings.discord_status_active_as, activeAccount.displayLabel)
                ?: "Active as ${activeAccount.displayLabel}"
            else -> appContext?.ctxStringResource(MR.strings.discord_status_local_preview)
                ?: "Local preview — connect your account to display on Discord"
        }
        return snapshot.copy(dispatchStatus = status)
    }

    private fun publishSnapshot(snapshot: DiscordActivitySnapshot): DiscordActivitySnapshot {
        val finalSnapshot = enrichDispatchStatus(snapshot)
        if (finalSnapshot.active) lastActiveSnapshot = finalSnapshot
        _state.value = finalSnapshot
        dispatchActivity(finalSnapshot)
        return finalSnapshot
    }

    private fun dispatchActivity(snapshot: DiscordActivitySnapshot) {
        dispatchExecutionCount++
        val ctx = appContext
        if (ctx != null) {
            val token = DiscordAccountStore.getActiveToken(preferences)
            if (token.isNotBlank()) {
                if (snapshot.active) {
                    val activity = buildGatewayActivity(
                        snapshot = snapshot,
                        configuredAppId = preferences.applicationId().get(),
                        showButtons = preferences.showButtons().get(),
                    )
                    DiscordRpcService.publishActivity(
                        context = ctx,
                        activity = activity,
                        startTimestampMs = snapshot.startTimestampMs,
                        preferences = preferences,
                        rawCoverFallback = snapshot.rawCoverUrl,
                    )
                } else {
                    DiscordRpcService.clearActivity(ctx)
                }
            }
        }

        val bridgeUrl = preferences.companionEndpointUrl().get().trim()
        if (bridgeUrl.isBlank()) return
        scope.launch {
            runCatching {
                val payload = JSONObject().apply {
                    put("active", snapshot.active)
                    put("application_id", snapshot.applicationId)
                    put("media_type", snapshot.mediaType?.name ?: "")
                    put("details", snapshot.details)
                    put("state", snapshot.state)
                    put("large_image", snapshot.largeImageKeyOrUrl)
                    put("large_text", snapshot.largeImageText)
                    put("small_image", snapshot.smallImageKey)
                    put("start_timestamp_ms", snapshot.startTimestampMs ?: JSONObject.NULL)
                    put("end_timestamp_ms", snapshot.endTimestampMs ?: JSONObject.NULL)
                    put("paused", snapshot.isPaused)
                }.toString()
                val req = Request.Builder()
                    .url(bridgeUrl)
                    .post(payload.toRequestBody("application/json; charset=utf-8".toMediaType()))
                    .build()
                httpClient.newCall(req).execute().close()
            }
        }
    }

    private fun formatDuration(ms: Long): String {
        val totalSec = (ms / 1000L).coerceAtLeast(0L)
        val hours = totalSec / 3600L
        val mins = (totalSec % 3600L) / 60L
        val secs = totalSec % 60L
        return if (hours > 0L) {
            String.format(Locale.US, "%d:%02d:%02d", hours, mins, secs)
        } else {
            String.format(Locale.US, "%02d:%02d", mins, secs)
        }
    }

    companion object {
        const val MANGA_DEBOUNCE_MS = 15_000L
        const val NAV_DEBOUNCE_MS = 2_500L
        internal const val MAX_CACHED_WORK_CATEGORIES = 256

        @Volatile
        var hasActiveInstance: Boolean = false
            private set

        /**
         * Avoids eagerly instantiating [DiscordRichPresenceManager] (and its OkHttp/coroutine scope)
         * during cold start or tab switches when Discord Rich Presence is disabled.
         */
        fun updateAppNavigationIfEnabled(
            screen: DiscordAppScreen,
            isIncognito: Boolean,
        ) {
            if (!hasActiveInstance) {
                val enabled = runCatching { Injekt.get<DiscordPreferences>().enabled().get() }.getOrDefault(false)
                if (!enabled) return
            }
            Injekt.get<DiscordRichPresenceManager>()
                .updateAppNavigationPresence(screen, isIncognito = isIncognito)
        }

        private fun normalizeChapterLabel(raw: String, fallback: String): String {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return fallback
            return CHAPTER_EN_PREFIX_REGEX.replaceFirst(trimmed, "Capítulo $1")
        }

        private fun normalizeEpisodeLabel(raw: String, fallback: String): String {
            val trimmed = raw.trim()
            if (trimmed.isBlank()) return fallback
            return EPISODE_EN_PREFIX_REGEX.replaceFirst(trimmed, "Episódio $1")
        }

        private val CHAPTER_EN_PREFIX_REGEX = Regex("^Chapter\\s+(.+)$", RegexOption.IGNORE_CASE)
        private val EPISODE_EN_PREFIX_REGEX = Regex("^Episode\\s+(.+)$", RegexOption.IGNORE_CASE)

        internal fun buildGatewayActivity(
            snapshot: DiscordActivitySnapshot,
            configuredAppId: String = "",
            showButtons: Boolean = false,
        ): Activity {
            val resolvedAppId = snapshot.applicationId
                .takeIf { DiscordOAuthClient.isValidApplicationId(it) }
                ?: DiscordOAuthClient.resolveRpcApplicationId(configuredAppId)

            val activityType = when (snapshot.mediaType) {
                DiscordMediaType.ANIME, DiscordMediaType.STREAMING -> ActivityType.WATCHING.value
                DiscordMediaType.MANGA, DiscordMediaType.NOVEL, DiscordMediaType.NAVIGATION, null -> ActivityType.PLAYING.value
            }

            val activityName: String = "Project Nox"
            val activityDetails: String?
            val activityState: String?
            val isGenericPrivate = snapshot.nsfwVerdict?.isNsfw == true &&
                snapshot.nsfwProtectionMode == DiscordNsfwProtectionMode.GENERIC_SAFE

            when (snapshot.presenceStyle) {
                DiscordPresenceStyle.MINIMAL -> {
                    activityDetails = when (snapshot.mediaType) {
                        DiscordMediaType.MANGA -> if (isGenericPrivate) "Sessão privada" else "Lendo no Project Nox"
                        DiscordMediaType.ANIME, DiscordMediaType.STREAMING -> if (isGenericPrivate) "Sessão privada" else "Assistindo no Project Nox"
                        DiscordMediaType.NOVEL -> if (isGenericPrivate) "Sessão privada" else "Lendo no Project Nox"
                        DiscordMediaType.NAVIGATION, null -> "Project Nox"
                    }
                    activityState = if (isGenericPrivate) "Sessão protegida" else snapshot.state.takeIf { it.isNotBlank() } ?: "No universo Nox"
                }
                DiscordPresenceStyle.COMPACT -> {
                    when (snapshot.mediaType) {
                        DiscordMediaType.MANGA, DiscordMediaType.NOVEL, DiscordMediaType.ANIME, DiscordMediaType.STREAMING -> {
                            activityDetails = if (isGenericPrivate) "Project Nox" else snapshot.details.ifBlank { "Project Nox" }
                            activityState = snapshot.state.takeIf { it.isNotBlank() } ?: when (snapshot.mediaType) {
                                DiscordMediaType.ANIME, DiscordMediaType.STREAMING -> "Assistindo no Project Nox"
                                else -> "Lendo no Project Nox"
                            }
                        }
                        DiscordMediaType.NAVIGATION, null -> {
                            activityDetails = snapshot.details.ifBlank { "Explorando no Project Nox" }
                            activityState = snapshot.state.takeIf { it.isNotBlank() }
                        }
                    }
                }
                DiscordPresenceStyle.NOX_SIGNATURE -> {
                    when (snapshot.mediaType) {
                        DiscordMediaType.MANGA -> {
                            activityDetails = if (isGenericPrivate) "Sessão privada" else snapshot.details.ifBlank { "Lendo no Project Nox" }
                            activityState = snapshot.state.takeIf { it.isNotBlank() } ?: "Lendo no Project Nox"
                        }
                        DiscordMediaType.NOVEL -> {
                            activityDetails = if (isGenericPrivate) "Sessão privada" else snapshot.details.ifBlank { "Lendo novel no Project Nox" }
                            activityState = snapshot.state.takeIf { it.isNotBlank() } ?: "Lendo no Project Nox"
                        }
                        DiscordMediaType.ANIME, DiscordMediaType.STREAMING -> {
                            activityDetails = if (isGenericPrivate) "Sessão privada" else snapshot.details.ifBlank { "Assistindo no Project Nox" }
                            activityState = snapshot.state.takeIf { it.isNotBlank() } ?: "Assistindo no Project Nox"
                        }
                        DiscordMediaType.NAVIGATION, null -> {
                            activityDetails = snapshot.details.ifBlank { "Explorando no Project Nox" }
                            activityState = snapshot.state.takeIf { it.isNotBlank() }
                        }
                    }
                }
            }

            val rawLarge = snapshot.largeImageKeyOrUrl.trim()
            val effectiveLarge = when {
                rawLarge == DiscordCoverFraming.NOX_LOGO_ASSET_KEY || rawLarge.isEmpty() ->
                    DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL
                rawLarge.startsWith("https://", ignoreCase = true) ||
                    rawLarge.startsWith("http://", ignoreCase = true) ||
                    rawLarge.startsWith("mp:") -> rawLarge
                else -> DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL
            }

            val isNavigationOrLogoFallback = snapshot.mediaType == DiscordMediaType.NAVIGATION ||
                effectiveLarge == DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL
            val effectiveSmall = if (isNavigationOrLogoFallback) {
                null
            } else {
                DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL
            }

            val includeButtons = showButtons && !isGenericPrivate
            return Activity(
                applicationId = resolvedAppId,
                name = activityName,
                details = activityDetails,
                state = activityState,
                type = activityType,
                timestamps = if (snapshot.startTimestampMs != null || snapshot.endTimestampMs != null) {
                    Activity.Timestamps(
                        start = snapshot.startTimestampMs,
                        end = snapshot.endTimestampMs,
                    )
                } else {
                    null
                },
                assets = Activity.Assets(
                    largeImage = effectiveLarge,
                    largeText = snapshot.largeImageText,
                    smallImage = effectiveSmall,
                    smallText = effectiveSmall?.let { "Project Nox" },
                ),
                buttons = if (includeButtons) listOf(NOX_DOWNLOAD_BUTTON_LABEL) else null,
                metadata = if (includeButtons) Activity.Metadata(buttonUrls = listOf(NOX_DOWNLOAD_BUTTON_URL)) else null,
            )
        }

        const val NOX_DOWNLOAD_BUTTON_LABEL = "Baixar Project Nox"
        const val NOX_DOWNLOAD_BUTTON_URL = "https://github.com/ProjectNox-org/project-nox-app"

        fun computeSmoothNovelProgressPercent(
            isAtBottom: Boolean,
            blockIndex: Int,
            totalBlocks: Int,
            scrollOffset: Int,
        ): Float {
            if (isAtBottom) return 100f
            if (totalBlocks <= 0) return 0f
            if (totalBlocks == 1) {
                return if (scrollOffset < 40) 0f else ((scrollOffset / 400f) * 100f).coerceIn(1f, 95f)
            }
            if (blockIndex <= 0 && scrollOffset < 40) return 0f
            val denom = (totalBlocks - 1).toFloat()
            val firstBlockFraction = if (blockIndex <= 0) (scrollOffset / 500f).coerceIn(0f, 0.85f) else 0f
            val effectiveIndex = blockIndex.coerceAtLeast(0).toFloat() + firstBlockFraction
            return ((effectiveIndex / denom) * 100f).coerceIn(0f, 99.9f)
        }
    }
}
