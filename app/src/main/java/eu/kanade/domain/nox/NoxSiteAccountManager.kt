package eu.kanade.domain.nox

import android.app.Application
import android.content.Context
import android.content.SharedPreferences
import android.os.Build
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.network.await
import eu.kanade.tachiyomi.source.Source
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import okhttp3.CacheControl
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import tachiyomi.domain.chapter.interactor.GetChaptersByMangaId
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.chapter.model.ChapterUpdate
import tachiyomi.domain.chapter.repository.ChapterRepository
import tachiyomi.domain.manga.model.Manga
import java.time.Instant
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap

sealed interface NoxDeviceAuthState {
    data object Idle : NoxDeviceAuthState
    data object Initializing : NoxDeviceAuthState
    data class WaitingForApproval(
        val userCode: String,
        val verificationUrl: String,
    ) : NoxDeviceAuthState
    data class Authorized(val displayName: String) : NoxDeviceAuthState
    data class Error(val message: String) : NoxDeviceAuthState
}

sealed interface NoxDirectLoginResult {
    data class Success(val displayName: String) : NoxDirectLoginResult
    data class RequiresTwoFactor(val message: String) : NoxDirectLoginResult
    data class Error(val message: String) : NoxDirectLoginResult
}

data class NoxRecoverResult(
    val ok: Boolean,
    val message: String,
)

data class NoxRewardFeedback(
    val chapterTitle: String,
    val xpGained: Int,
    val level: Int,
    val leveledUp: Boolean,
    val progressPercent: Int,
    val rankPosition: Int?,
    val achievements: List<NoxUnlockedAchievementEventDto>,
)

data class NoxMangaSyncSummary(
    val syncedFromSiteCount: Int = 0,
    val lastSyncedAtMs: Long = 0L,
    val resumeChapterTitle: String? = null,
    val resumePage: Int? = null,
)

class NoxSiteAccountManager(
    private val app: Application,
    private val networkHelper: NetworkHelper,
    private val chapterRepository: ChapterRepository,
    private val getChaptersByMangaId: GetChaptersByMangaId,
) {
    private val vault = NoxSiteVault(app)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val apiClient: OkHttpClient by lazy { buildNoxApiClient(networkHelper.client) }
    private val refreshMutex = Mutex()
    private val syncQueueMutex = Mutex()
    private val telemetryMutex = Mutex()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        explicitNulls = false
    }
    private val jsonMediaType = "application/json; charset=utf-8".toMediaType()

    private val _session = MutableStateFlow(vault.loadSession())
    val session: StateFlow<NoxVaultSession?> = _session.asStateFlow()

    private val _ranking = MutableStateFlow<NoxRankingResponseDto?>(null)
    val ranking: StateFlow<NoxRankingResponseDto?> = _ranking.asStateFlow()

    private val _history = MutableStateFlow<List<NoxHistoryItemDto>>(emptyList())
    val history: StateFlow<List<NoxHistoryItemDto>> = _history.asStateFlow()

    private val _achievements = MutableStateFlow<NoxAchievementsResponse?>(null)
    val achievements: StateFlow<NoxAchievementsResponse?> = _achievements.asStateFlow()

    private val _sessionsList = MutableStateFlow<List<NoxConnectedDeviceDto>>(emptyList())
    val sessionsList: StateFlow<List<NoxConnectedDeviceDto>> = _sessionsList.asStateFlow()

    private val _deviceAuthState = MutableStateFlow<NoxDeviceAuthState>(NoxDeviceAuthState.Idle)
    val deviceAuthState: StateFlow<NoxDeviceAuthState> = _deviceAuthState.asStateFlow()

    private val _pendingSyncCount = MutableStateFlow(vault.loadSyncQueue().size)
    val pendingSyncCount: StateFlow<Int> = _pendingSyncCount.asStateFlow()

    private val _rewardEvents = MutableSharedFlow<NoxRewardFeedback>(extraBufferCapacity = 8)
    val rewardEvents: SharedFlow<NoxRewardFeedback> = _rewardEvents.asSharedFlow()

    private val _adultCatalogEnabled = MutableStateFlow(readExtensionAdultPref())
    val adultCatalogEnabled: StateFlow<Boolean> = _adultCatalogEnabled.asStateFlow()

    private val _headerExpanded = MutableStateFlow(readHeaderExpandedPref())
    val headerExpanded: StateFlow<Boolean> = _headerExpanded.asStateFlow()

    private val _catalogConfigVersion = MutableStateFlow(0L)
    val catalogConfigVersion: StateFlow<Long> = _catalogConfigVersion.asStateFlow()

    private val noxExtensionPrefs: SharedPreferences by lazy {
        app.getSharedPreferences("source_${ProjectNoxConstants.OFFICIAL_SOURCE_ID}", Context.MODE_PRIVATE)
    }

    @Volatile
    private var isReconcilingAdultPrefs = false

    private val extensionPrefsListener = SharedPreferences.OnSharedPreferenceChangeListener { prefs, key ->
        if (isReconcilingAdultPrefs) return@OnSharedPreferenceChangeListener
        when (key) {
            PREF_ADULT_ENABLED, LEGACY_PREF_CATALOG_MODE -> {
                reconcileAdultPrefsFromStore(changedKey = key)
            }
            PREF_NOX_HOST_LOGOUT_NONCE -> {
                val nonce = prefs.getLong(PREF_NOX_HOST_LOGOUT_NONCE, 0L)
                if (nonce > lastHandledExtLogoutNonce && _session.value != null) {
                    lastHandledExtLogoutNonce = nonce
                    scope.launch { logout() }
                } else {
                    lastHandledExtLogoutNonce = nonce
                }
            }
        }
    }

    @Volatile
    private var lastHandledExtLogoutNonce: Long = 0L

    private val mangaSyncMap = ConcurrentHashMap<Long, MutableStateFlow<NoxMangaSyncSummary>>()

    private var authPollingJob: Job? = null
    private var heartbeatTickerJob: Job? = null
    private var readerDelayRetryJob: Job? = null

    @Volatile
    private var isReaderForeground = false

    @Volatile
    private var activeChapterUuid: String? = null

    @Volatile
    private var activeChapterTitle: String = ""

    @Volatile
    private var activeSessionToken: String? = null

    @Volatile
    private var activeMinDwellSec: Int = 30

    @Volatile
    private var activeSessionStartedMs: Long = 0L

    @Volatile
    private var lastHeartbeatSentMs: Long = 0L

    @Volatile
    private var lastPageProgressSentIdx: Int = -1

    @Volatile
    private var activeMaxPageSeen: Int = 1

    @Volatile
    private var activeTotalPages: Int = 1

    @Volatile
    private var activeReachedLastPage: Boolean = false

    @Volatile
    private var activeChapterCompletedClaimed: Boolean = false

    @Volatile
    private var pendingCompletePage: Int? = null

    init {
        runCatching {
            lastHandledExtLogoutNonce = noxExtensionPrefs.getLong(PREF_NOX_HOST_LOGOUT_NONCE, 0L)
            noxExtensionPrefs.registerOnSharedPreferenceChangeListener(extensionPrefsListener)
            syncHostSessionFlags(_session.value)
            reconcileAdultPrefsFromStore(changedKey = null, bumpVersion = false)
        }
        if (_session.value != null) {
            scope.launch {
                refreshProfile()
                flushOfflineQueue()
            }
        }
    }

    fun isAdultAccountEligible(session: NoxVaultSession? = _session.value): Boolean {
        if (session == null) return false
        return !session.ageStatus.trim().equals("MINOR", ignoreCase = true)
    }

    fun isOfficialProjectNoxSource(sourceId: Long): Boolean {
        return sourceId == ProjectNoxConstants.OFFICIAL_SOURCE_ID
    }

    fun isOfficialProjectNoxSource(source: Source?): Boolean {
        return source?.id == ProjectNoxConstants.OFFICIAL_SOURCE_ID
    }

    fun getMangaSyncFlow(mangaId: Long): StateFlow<NoxMangaSyncSummary> {
        return mangaSyncMap.getOrPut(mangaId) { MutableStateFlow(NoxMangaSyncSummary()) }.asStateFlow()
    }

    fun startDeviceAuth() {
        authPollingJob?.cancel()
        _deviceAuthState.value = NoxDeviceAuthState.Initializing

        authPollingJob = scope.launch {
            val (verifier, challenge) = vault.generatePkcePair()
            val rawManufacturer = Build.MANUFACTURER.trim().takeIf {
                it.isNotBlank() && !it.equals("unknown", ignoreCase = true)
            }
            val rawModel = Build.MODEL.trim()
            val deviceName = listOfNotNull(rawManufacturer, rawModel.takeIf { it.isNotBlank() })
                .joinToString(" ")
                .ifBlank { "Dispositivo Project Schicksal" }
                .take(60)
            val initBody = json.encodeToString(
                NoxDeviceInitRequest(
                    codeChallenge = challenge,
                    deviceName = deviceName,
                ),
            )

            val initResp = runCatching {
                executeJsonRequest(
                    url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/auth/device",
                    method = "POST",
                    jsonBody = initBody,
                    authenticated = false,
                )
            }.getOrElse { err ->
                _deviceAuthState.value =
                    NoxDeviceAuthState.Error(err.message ?: "Falha de conexão com o Project Schicksal.")
                return@launch
            }

            val dto = initResp.use { resp ->
                val text = resp.body.string()
                if (!resp.isSuccessful) {
                    _deviceAuthState.value = NoxDeviceAuthState.Error("Erro ao iniciar login (${resp.code}).")
                    return@launch
                }
                val parsed = runCatching { json.decodeFromString<NoxDeviceInitResponse>(text) }.getOrNull()
                if (parsed == null || parsed.deviceCode.isBlank() || parsed.userCode.isBlank()) {
                    _deviceAuthState.value =
                        NoxDeviceAuthState.Error(parsed?.error?.ifBlank { null } ?: "Resposta inválida do servidor.")
                    return@launch
                }
                parsed
            }

            val targetUrl = dto.verificationUriComplete.ifBlank { dto.verificationUri }
            _deviceAuthState.value = NoxDeviceAuthState.WaitingForApproval(
                userCode = dto.userCode,
                verificationUrl = targetUrl,
            )

            var intervalMs = (dto.interval.coerceIn(2, 10)) * 1000L
            val deadlineMs = System.currentTimeMillis() + (dto.expiresIn.coerceIn(60, 900) * 1000L)
            var authorized = false

            while (isActive && System.currentTimeMillis() < deadlineMs) {
                delay(intervalMs)
                val tokenBody = json.encodeToString(
                    NoxTokenExchangeRequest(deviceCode = dto.deviceCode, codeVerifier = verifier),
                )
                val pollResp = runCatching {
                    executeJsonRequest(
                        url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/auth/token",
                        method = "POST",
                        jsonBody = tokenBody,
                        authenticated = false,
                    )
                }.getOrNull() ?: continue

                val tokenDto = pollResp.use {
                    runCatching { json.decodeFromString<NoxTokenResponse>(it.body.string()) }.getOrNull()
                } ?: continue

                if (tokenDto.ok && tokenDto.accessToken.isNotBlank()) {
                    authorized = true
                    val initial = NoxVaultSession(
                        accessToken = tokenDto.accessToken,
                        refreshToken = tokenDto.refreshToken,
                        expiresAtEpochMs = parseEpochMs(tokenDto.expiresAt, tokenDto.expiresIn),
                        scopes = tokenDto.scopes,
                        lastSyncedEpochMs = System.currentTimeMillis(),
                    )
                    vault.saveSession(initial)
                    _session.value = initial
                    syncHostSessionFlags(initial)
                    val refreshed = refreshProfile().getOrElse { initial }
                    _deviceAuthState.value = NoxDeviceAuthState.Authorized(
                        refreshed.displayName.ifBlank { refreshed.username.ifBlank { "Leitor Project Schicksal" } },
                    )
                    flushOfflineQueue()
                    refreshHistory()
                    refreshRanking()
                    break
                }

                when (tokenDto.error) {
                    "authorization_pending" -> Unit
                    "slow_down" -> {
                        intervalMs = (intervalMs + 5_000L).coerceAtMost(30_000L)
                    }
                    "access_denied" -> {
                        _deviceAuthState.value = NoxDeviceAuthState.Error("Autorização recusada no site.")
                        return@launch
                    }
                    "expired_token" -> {
                        _deviceAuthState.value = NoxDeviceAuthState.Error("Código expirado. Gere um novo.")
                        return@launch
                    }
                    else -> {
                        _deviceAuthState.value = NoxDeviceAuthState.Error(
                            tokenDto.message.ifBlank { "Falha ao concluir autorização." },
                        )
                        return@launch
                    }
                }
            }
            if (!authorized && isActive) {
                _deviceAuthState.value = NoxDeviceAuthState.Error("Código expirado. Gere um novo.")
            }
        }
    }

    fun consumeDeviceAuthState() {
        if (_deviceAuthState.value is NoxDeviceAuthState.Authorized ||
            _deviceAuthState.value is NoxDeviceAuthState.Error
        ) {
            _deviceAuthState.value = NoxDeviceAuthState.Idle
        }
    }

    fun cancelDeviceAuth() {
        authPollingJob?.cancel()
        _deviceAuthState.value = NoxDeviceAuthState.Idle
    }

    suspend fun loginWithCredentials(
        identifier: String,
        password: String,
        totpCode: String? = null,
    ): NoxDirectLoginResult {
        val cleanId = identifier.trim()
        if (cleanId.isEmpty()) {
            return NoxDirectLoginResult.Error("Informe seu e-mail ou @usuário.")
        }
        if (password.isEmpty()) {
            return NoxDirectLoginResult.Error("Informe sua senha.")
        }

        val rawManufacturer = Build.MANUFACTURER.trim().takeIf {
            it.isNotBlank() && !it.equals("unknown", ignoreCase = true)
        }
        val rawModel = Build.MODEL.trim()
        val deviceName = listOfNotNull(rawManufacturer, rawModel.takeIf { it.isNotBlank() })
            .joinToString(" ")
            .ifBlank { "Dispositivo Project Schicksal" }
            .take(60)

        val cleanTotp = totpCode
            ?.filter { it.isLetterOrDigit() }
            ?.uppercase()
            ?.takeIf { it.isNotEmpty() }
        val payload = json.encodeToString(
            NoxDirectLoginRequest(
                identifier = cleanId,
                password = password,
                totpCode = cleanTotp,
                deviceName = deviceName,
                clientKind = ProjectNoxConstants.CLIENT_KIND_NOX_APP,
            ),
        )

        val resp = runCatching {
            executeJsonRequest(
                url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/auth/login",
                method = "POST",
                jsonBody = payload,
                authenticated = false,
            )
        }.getOrElse { err ->
            return NoxDirectLoginResult.Error(err.message ?: "Falha de conexão com o Project Schicksal.")
        }

        return resp.use { r ->
            val code = r.code
            val rawBody = r.body.string()
            val dto = runCatching { json.decodeFromString<NoxTokenResponse>(rawBody) }.getOrNull()
            when {
                dto?.requires2fa == true -> NoxDirectLoginResult.RequiresTwoFactor(
                    dto.message.ifBlank { "Conta com 2FA ativo. Informe o código de verificação." },
                )
                dto?.ok == true && dto.accessToken.isNotBlank() -> {
                    val initial = NoxVaultSession(
                        accessToken = dto.accessToken,
                        refreshToken = dto.refreshToken,
                        expiresAtEpochMs = parseEpochMs(dto.expiresAt, dto.expiresIn),
                        scopes = dto.scopes,
                        lastSyncedEpochMs = System.currentTimeMillis(),
                    )
                    vault.saveSession(initial)
                    _session.value = initial
                    syncHostSessionFlags(initial)
                    val refreshed = refreshProfile().getOrElse { initial }
                    val display = refreshed.displayName.ifBlank {
                        refreshed.username.ifBlank { "Leitor Project Schicksal" }
                    }
                    _deviceAuthState.value = NoxDeviceAuthState.Authorized(display)
                    flushOfflineQueue()
                    refreshHistory()
                    refreshRanking()
                    NoxDirectLoginResult.Success(display)
                }
                else -> NoxDirectLoginResult.Error(
                    dto?.message?.takeIf { it.isNotBlank() } ?: when (code) {
                        401 -> "E-mail/usuário ou senha incorretos."
                        403 -> "Sua conta está temporariamente impedida de entrar."
                        429 -> "Muitas tentativas seguidas. Aguarde alguns instantes e tente novamente."
                        else -> "Não foi possível entrar na sua conta ($code)."
                    },
                )
            }
        }
    }

    suspend fun requestPasswordRecovery(identifier: String): NoxRecoverResult {
        val clean = identifier.trim()
        if (clean.isEmpty()) {
            return NoxRecoverResult(ok = false, message = "Informe seu e-mail ou @usuário.")
        }
        val payload = json.encodeToString(NoxRecoverRequest(identifier = clean))
        val resp = runCatching {
            executeJsonRequest(
                url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/auth/recover",
                method = "POST",
                jsonBody = payload,
                authenticated = false,
            )
        }.getOrElse { err ->
            return NoxRecoverResult(ok = false, message = err.message ?: "Falha de conexão.")
        }
        return resp.use { r ->
            val code = r.code
            val dto = runCatching { json.decodeFromString<NoxRecoverResponse>(r.body.string()) }.getOrNull()
            if (!r.isSuccessful || dto?.ok != true) {
                NoxRecoverResult(
                    ok = false,
                    message = dto?.message?.takeIf { it.isNotBlank() }
                        ?: "Não foi possível solicitar a recuperação agora ($code).",
                )
            } else {
                NoxRecoverResult(
                    ok = true,
                    message = dto.message.ifBlank {
                        "Se a conta existir e estiver ativa, enviamos as instruções para seu e-mail."
                    },
                )
            }
        }
    }

    suspend fun connectManualToken(rawToken: String): Result<NoxVaultSession> = runCatching {
        val clean = rawToken.trim()
        require(clean.length >= 16) { "Token inválido." }
        val temp = NoxVaultSession(accessToken = clean, lastSyncedEpochMs = System.currentTimeMillis())
        vault.saveSession(temp)
        _session.value = temp
        refreshProfile().getOrElse { err ->
            clearLocalSession(preserveQueue = true)
            throw err
        }.also {
            flushOfflineQueue()
            refreshHistory()
        }
    }

    suspend fun refreshProfile(): Result<NoxVaultSession> = runCatching {
        val current = vault.loadSession() ?: throw IllegalStateException("Conta não conectada.")
        val resp = executeJsonRequest(
            url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/me",
            method = "GET",
            authenticated = true,
        )
        resp.use {
            if (it.code == 401) {
                clearLocalSession(preserveQueue = true)
                throw IllegalStateException("Sessão expirada ou revogada.")
            }
            if (it.code == 403) {
                throw IllegalStateException("Permissão insuficiente ou conta restrita.")
            }
            if (!it.isSuccessful) {
                throw IllegalStateException("Erro ao sincronizar perfil (${it.code}).")
            }
            val dto = json.decodeFromString<NoxMeResponse>(it.body.string())
            val user = dto.user ?: throw IllegalStateException("Perfil indisponível.")
            val latestAuth = vault.loadSession() ?: current
            val updated = latestAuth.copy(
                userId = user.id,
                username = user.username,
                displayName = user.displayName.ifBlank { user.username },
                bio = user.bio.orEmpty(),
                profileUrl = user.profileUrl.orEmpty(),
                avatarUrl = user.avatarUrl.orEmpty(),
                avatarCropX = (user.avatarCrop?.x ?: 50f).coerceIn(0f, 100f),
                avatarCropY = (user.avatarCrop?.y ?: 50f).coerceIn(0f, 100f),
                avatarCropZoom = (user.avatarCrop?.zoom ?: 1f).coerceIn(1f, 3f),
                bannerUrl = user.bannerUrl.orEmpty(),
                bannerCropX = (user.bannerCrop?.x ?: 50f).coerceIn(0f, 100f),
                bannerCropY = (user.bannerCrop?.y ?: 50f).coerceIn(0f, 100f),
                bannerCropZoom = (user.bannerCrop?.zoom ?: 1f).coerceIn(1f, 3f),
                bannerName = user.bannerName.orEmpty(),
                frameId = user.avatarFrame?.id.orEmpty(),
                frameName = user.avatarFrame?.name.orEmpty(),
                frameColor = user.avatarFrame?.color.orEmpty(),
                nameColor = user.nameColor.orEmpty(),
                equippedTitle = user.equippedTitle.orEmpty(),
                badgeIcon = user.badge?.icon.orEmpty(),
                badgeTitle = user.badge?.title.orEmpty(),
                level = dto.progression?.level ?: 1,
                nextLevel = dto.progression?.nextLevel ?: 2,
                xp = dto.progression?.xp ?: 0L,
                seasonXp = dto.progression?.seasonXp ?: 0L,
                lifetimeXp = dto.progression?.lifetimeXp ?: 0L,
                progressPercent = dto.progression?.progressPercent ?: 0,
                xpNeededForNext = dto.progression?.xpNeededForNext ?: 150L,
                rankPosition = dto.ranking?.position ?: 0,
                seasonName = dto.ranking?.season?.name.orEmpty(),
                seasonNumber = dto.ranking?.season?.number ?: 0,
                unlockedAchievements = dto.achievements?.unlockedCount ?: 0,
                totalAchievements = dto.achievements?.totalActive ?: 0,
                ageStatus = dto.preferences?.ageStatus
                    ?.trim()
                    ?.uppercase()
                    ?.takeIf { it == "ADULT" || it == "MINOR" || it == "UNKNOWN" }
                    ?: "UNKNOWN",
                adultAllowed = (dto.preferences?.adultAllowed == true) ||
                    !(dto.preferences?.ageStatus?.trim().equals("MINOR", ignoreCase = true)),
                blurNsfw = if (dto.preferences?.ageStatus?.trim().equals("MINOR", ignoreCase = true)) {
                    true
                } else {
                    dto.preferences?.blurNsfw != false
                },
                xpEligible = dto.capabilities?.xpEligible == true,
                xpReason = dto.capabilities?.xpReason.orEmpty(),
                hourlyLimit = dto.xpLimits?.hourlyLimit ?: 15,
                hourlyUsed = dto.xpLimits?.hourlyUsed ?: 0,
                dailyLimit = dto.xpLimits?.dailyLimit ?: 40,
                dailyUsed = dto.xpLimits?.dailyUsed ?: 0,
                cooldownSeconds = dto.xpLimits?.cooldownSeconds ?: 90,
                lastSyncedEpochMs = System.currentTimeMillis(),
            )
            vault.saveSession(updated)
            _session.value = updated
            syncHostSessionFlags(updated)
            if (!isAdultAccountEligible(updated)) {
                setAdultCatalogConfig(enabled = false)
            }
            scope.launch { refreshHistory(limit = 20) }
            updated
        }
    }

    suspend fun refreshRanking(page: Int = 1): Result<NoxRankingResponseDto> = runCatching {
        val resp = executeJsonRequest(
            url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/ranking?page=$page",
            method = "GET",
            authenticated = _session.value != null,
        )
        resp.use {
            if (!it.isSuccessful) throw IllegalStateException("Ranking indisponível (${it.code}).")
            val dto = json.decodeFromString<NoxRankingResponseDto>(it.body.string())
            _ranking.value = dto
            dto
        }
    }

    suspend fun refreshHistory(limit: Int = 40): Result<List<NoxHistoryItemDto>> = runCatching {
        if (_session.value == null) return@runCatching emptyList()
        val resp = executeJsonRequest(
            url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/history?limit=$limit",
            method = "GET",
            authenticated = true,
        )
        resp.use {
            if (!it.isSuccessful) throw IllegalStateException("Histórico indisponível (${it.code}).")
            val dto = json.decodeFromString<NoxHistoryResponse>(it.body.string())
            _history.value = dto.items
            dto.items
        }
    }

    suspend fun refreshAchievements(): Result<NoxAchievementsResponse> = runCatching {
        val resp = executeJsonRequest(
            url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/achievements",
            method = "GET",
            authenticated = true,
        )
        resp.use {
            if (!it.isSuccessful) throw IllegalStateException("Conquistas indisponíveis (${it.code}).")
            val dto = json.decodeFromString<NoxAchievementsResponse>(it.body.string())
            _achievements.value = dto
            dto
        }
    }

    suspend fun refreshSessions(): Result<List<NoxConnectedDeviceDto>> = runCatching {
        val resp = executeJsonRequest(
            url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/sessions",
            method = "GET",
            authenticated = true,
        )
        resp.use {
            if (!it.isSuccessful) throw IllegalStateException("Sessões indisponíveis (${it.code}).")
            val dto = json.decodeFromString<NoxSessionsResponse>(it.body.string())
            _sessionsList.value = dto.sessions
            dto.sessions
        }
    }

    suspend fun revokeRemoteSession(tokenId: String): Boolean {
        return runCatching {
            val resp = executeJsonRequest(
                url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/sessions?id=$tokenId",
                method = "DELETE",
                authenticated = true,
            )
            resp.use {
                if (it.isSuccessful) {
                    refreshSessions()
                    true
                } else {
                    false
                }
            }
        }.getOrDefault(false)
    }

    suspend fun logout() {
        runCatching {
            val cur = vault.loadSession() ?: _session.value
            if (cur != null && cur.accessToken.isNotBlank()) {
                val body = if (cur.refreshToken.isNotBlank()) {
                    json.encodeToString(NoxRefreshRequest(cur.refreshToken))
                } else {
                    "{}"
                }
                apiClient.newCall(
                    buildRequest(
                        url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/auth/revoke",
                        method = "POST",
                        jsonBody = body,
                        token = cur.accessToken,
                    ),
                ).await().close()
            }
        }
        clearLocalSession()
    }

    private fun clearLocalSession(preserveQueue: Boolean = false) {
        authPollingJob?.cancel()
        readerDelayRetryJob?.cancel()
        if (preserveQueue) {
            vault.clearAuthOnly()
        } else {
            vault.clearSession()
            _pendingSyncCount.value = 0
        }
        _session.value = null
        syncHostSessionFlags(null)
        _ranking.value = null
        _history.value = emptyList()
        _achievements.value = null
        _sessionsList.value = emptyList()
        mangaSyncMap.clear()
        _deviceAuthState.value = NoxDeviceAuthState.Idle
        setAdultCatalogConfig(enabled = false)
        _catalogConfigVersion.value = _catalogConfigVersion.value + 1L
    }

    fun setAdultCatalogConfig(enabled: Boolean) {
        val effectiveEnabled = enabled && isAdultAccountEligible()
        writeAdultPrefsSynced(effectiveEnabled, bumpVersion = true)
    }

    private fun reconcileAdultPrefsFromStore(changedKey: String?, bumpVersion: Boolean = true) {
        val storedEnabled = readExtensionAdultPref()
        val hasLegacyMode = runCatching { noxExtensionPrefs.contains(LEGACY_PREF_CATALOG_MODE) }.getOrDefault(false)
        val legacyMode = if (hasLegacyMode) {
            readExtensionLegacyCatalogModePref()
        } else {
            null
        }
        val eligible = isAdultAccountEligible()

        val migratedEnabled = when {
            !eligible -> false
            legacyMode != null && legacyMode in LEGACY_ADULT_ON_MODES -> true
            changedKey == LEGACY_PREF_CATALOG_MODE && legacyMode != null -> false
            else -> storedEnabled
        }

        val needsWrite = migratedEnabled != storedEnabled || hasLegacyMode
        val stateChanged = migratedEnabled != _adultCatalogEnabled.value
        if (needsWrite || stateChanged) {
            writeAdultPrefsSynced(
                enabled = migratedEnabled,
                bumpVersion = bumpVersion && stateChanged,
                removeLegacyMode = hasLegacyMode,
            )
        }
    }

    private fun writeAdultPrefsSynced(
        enabled: Boolean,
        bumpVersion: Boolean,
        removeLegacyMode: Boolean = true,
    ) {
        isReconcilingAdultPrefs = true
        try {
            runCatching {
                val editor = noxExtensionPrefs.edit()
                    .putBoolean(PREF_ADULT_ENABLED, enabled)
                if (removeLegacyMode) {
                    editor.remove(LEGACY_PREF_CATALOG_MODE)
                }
                editor.apply()
            }
        } finally {
            isReconcilingAdultPrefs = false
        }
        val stateChanged = _adultCatalogEnabled.value != enabled
        _adultCatalogEnabled.value = enabled
        if (bumpVersion && stateChanged) {
            _catalogConfigVersion.value = _catalogConfigVersion.value + 1L
        }
    }

    private fun syncHostSessionFlags(session: NoxVaultSession?) {
        runCatching {
            val prevEpoch = noxExtensionPrefs.getLong(PREF_NOX_HOST_SESSION_EPOCH, 0L)
            val prevActive = noxExtensionPrefs.getBoolean(PREF_NOX_HOST_SESSION_ACTIVE, false)
            val prevUserId = noxExtensionPrefs.getString(PREF_NOX_HOST_USER_ID, "").orEmpty()
            val newActive = session != null
            val newUserId = session?.userId.orEmpty()
            val identityChanged = (prevActive != newActive) || (newActive && newUserId != prevUserId)
            val nextEpoch = if (identityChanged) prevEpoch + 1L else prevEpoch.coerceAtLeast(1L)

            val editor = noxExtensionPrefs.edit()
                .putInt(PREF_NOX_HOST_PROTOCOL_VERSION, HOST_PROTOCOL_VERSION)
                .putString(PREF_NOX_HOST_BASE_URL, ProjectNoxConstants.OFFICIAL_SITE_URL)
                .putLong(PREF_NOX_HOST_SESSION_EPOCH, nextEpoch)

            if (session != null) {
                editor
                    .putBoolean(PREF_NOX_HOST_SESSION_ACTIVE, true)
                    .putString(PREF_NOX_HOST_USER_ID, session.userId)
                    .putString(PREF_NOX_HOST_AGE_STATUS, session.ageStatus)
                    .putBoolean(PREF_NOX_HOST_XP_ELIGIBLE, session.xpEligible)
                    .putString(PREF_NOX_HOST_XP_REASON, session.xpReason)
                    .putString(PREF_NOX_HOST_DISPLAY_NAME, session.displayName.ifBlank { session.username })
                    .putString(PREF_NOX_HOST_USERNAME, session.username)
                    .putString(PREF_NOX_HOST_AVATAR_URL, session.avatarUrl)
                    .putFloat(PREF_NOX_HOST_AVATAR_CROP_X, session.avatarCropX.coerceIn(0f, 100f))
                    .putFloat(PREF_NOX_HOST_AVATAR_CROP_Y, session.avatarCropY.coerceIn(0f, 100f))
                    .putFloat(PREF_NOX_HOST_AVATAR_CROP_ZOOM, session.avatarCropZoom.coerceIn(1f, 3f))
                    .putString(PREF_NOX_HOST_BANNER_URL, session.bannerUrl)
                    .putFloat(PREF_NOX_HOST_BANNER_CROP_X, session.bannerCropX.coerceIn(0f, 100f))
                    .putFloat(PREF_NOX_HOST_BANNER_CROP_Y, session.bannerCropY.coerceIn(0f, 100f))
                    .putFloat(PREF_NOX_HOST_BANNER_CROP_ZOOM, session.bannerCropZoom.coerceIn(1f, 3f))
                    .putString(PREF_NOX_HOST_FRAME_NAME, session.frameName)
                    .putString(PREF_NOX_HOST_FRAME_COLOR, session.frameColor)
                    .putString(PREF_NOX_HOST_EQUIPPED_TITLE, session.equippedTitle)
                    .putInt(PREF_NOX_HOST_LEVEL, session.level)
                    .putLong(PREF_NOX_HOST_SEASON_XP, session.seasonXp.coerceAtLeast(session.xp))
                    .putInt(PREF_NOX_HOST_PROGRESS_PERCENT, session.progressPercent.coerceIn(0, 100))
                    .putInt(PREF_NOX_HOST_UNLOCKED_ACH, session.unlockedAchievements)
                    .putInt(PREF_NOX_HOST_TOTAL_ACH, session.totalAchievements)
                    .putInt(PREF_NOX_HOST_RANK, session.rankPosition)
                    // Drop any standalone extension token so the official host `nox_app` session is the single source of truth.
                    .remove(EXT_KEY_ENCRYPTED_SESSION)
                    .remove(EXT_LEGACY_KEY_ENCRYPTED_SESSION)
            } else {
                editor
                    .putBoolean(PREF_NOX_HOST_SESSION_ACTIVE, false)
                    .remove(PREF_NOX_HOST_USER_ID)
                    .remove(PREF_NOX_HOST_AGE_STATUS)
                    .remove(PREF_NOX_HOST_XP_ELIGIBLE)
                    .remove(PREF_NOX_HOST_XP_REASON)
                    .remove(PREF_NOX_HOST_DISPLAY_NAME)
                    .remove(PREF_NOX_HOST_USERNAME)
                    .remove(PREF_NOX_HOST_AVATAR_URL)
                    .remove(PREF_NOX_HOST_AVATAR_CROP_X)
                    .remove(PREF_NOX_HOST_AVATAR_CROP_Y)
                    .remove(PREF_NOX_HOST_AVATAR_CROP_ZOOM)
                    .remove(PREF_NOX_HOST_BANNER_URL)
                    .remove(PREF_NOX_HOST_BANNER_CROP_X)
                    .remove(PREF_NOX_HOST_BANNER_CROP_Y)
                    .remove(PREF_NOX_HOST_BANNER_CROP_ZOOM)
                    .remove(PREF_NOX_HOST_FRAME_NAME)
                    .remove(PREF_NOX_HOST_FRAME_COLOR)
                    .remove(PREF_NOX_HOST_EQUIPPED_TITLE)
                    .remove(PREF_NOX_HOST_LEVEL)
                    .remove(PREF_NOX_HOST_SEASON_XP)
                    .remove(PREF_NOX_HOST_PROGRESS_PERCENT)
                    .remove(PREF_NOX_HOST_UNLOCKED_ACH)
                    .remove(PREF_NOX_HOST_TOTAL_ACH)
                    .remove(PREF_NOX_HOST_RANK)
                    .remove(EXT_KEY_ENCRYPTED_SESSION)
                    .remove(EXT_LEGACY_KEY_ENCRYPTED_SESSION)
            }
            editor.apply()
            if (identityChanged) {
                if (newUserId != prevUserId) {
                    setAdultCatalogConfig(enabled = false)
                }
                _catalogConfigVersion.value = _catalogConfigVersion.value + 1L
            }
        }
    }

    fun isProgressSyncEnabled(): Boolean {
        return runCatching {
            app.getSharedPreferences("source_${ProjectNoxConstants.OFFICIAL_SOURCE_ID}", Context.MODE_PRIVATE)
                .getBoolean("pref_sync_progress", true)
        }.getOrDefault(true)
    }

    fun setHeaderExpanded(expanded: Boolean) {
        runCatching {
            app.getSharedPreferences("source_${ProjectNoxConstants.OFFICIAL_SOURCE_ID}", Context.MODE_PRIVATE)
                .edit()
                .putBoolean(PREF_HEADER_EXPANDED, expanded)
                .apply()
        }
        _headerExpanded.value = expanded
    }

    fun toggleHeaderExpanded() {
        setHeaderExpanded(!_headerExpanded.value)
    }

    private fun readHeaderExpandedPref(): Boolean {
        return runCatching {
            app.getSharedPreferences("source_${ProjectNoxConstants.OFFICIAL_SOURCE_ID}", Context.MODE_PRIVATE)
                .getBoolean(PREF_HEADER_EXPANDED, false)
        }.getOrDefault(false)
    }

    private fun readExtensionAdultPref(): Boolean {
        return runCatching {
            app.getSharedPreferences("source_${ProjectNoxConstants.OFFICIAL_SOURCE_ID}", Context.MODE_PRIVATE)
                .getBoolean("pref_show_adult_18", false)
        }.getOrDefault(false)
    }

    private fun readExtensionLegacyCatalogModePref(): String? {
        return runCatching {
            app.getSharedPreferences("source_${ProjectNoxConstants.OFFICIAL_SOURCE_ID}", Context.MODE_PRIVATE)
                .getString(LEGACY_PREF_CATALOG_MODE, null)
                ?.trim()
                ?.lowercase()
        }.getOrNull()
    }

    // =========================================================================
    // Bidirectional Sync: Manga / Chapters / Manual Read / History
    // =========================================================================

    fun syncWorkProgressFromSite(manga: Manga) {
        if (!isOfficialProjectNoxSource(manga.source) || _session.value == null || !isProgressSyncEnabled()) return
        val slug = extractWorkSlug(manga.url) ?: return

        scope.launch {
            runCatching {
                val resp = executeJsonRequest(
                    url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/progress?work_slug=$slug&limit=300",
                    method = "GET",
                    authenticated = true,
                )
                resp.use {
                    if (!it.isSuccessful) return@launch
                    val dto = json.decodeFromString<NoxProgressPullResponse>(it.body.string())
                    if (!dto.ok || dto.items.isEmpty()) return@launch

                    val byChapterUuid = dto.items.associateBy { item -> item.chapterId }
                    val localChapters = getChaptersByMangaId.await(manga.id, applyScanlatorFilter = false)
                    val updates = mutableListOf<ChapterUpdate>()
                    var bestResumeItem: NoxProgressItemDto? = null
                    var bestResumeUpdatedMs = 0L

                    for (ch in localChapters) {
                        val uuid = extractChapterUuid(ch.url) ?: continue
                        val remote = byChapterUuid[uuid] ?: continue
                        val remotePageIdx = (remote.page - 1).coerceAtLeast(0)
                        val remoteCompleted = remote.completedAt != null
                        val remoteTs = parseIsoMs(remote.updatedAt)

                        if (remoteTs > bestResumeUpdatedMs) {
                            bestResumeUpdatedMs = remoteTs
                            bestResumeItem = remote
                        }

                        val needReadUpdate = remoteCompleted && !ch.read
                        val needPageUpdate =
                            !remoteCompleted && remotePageIdx > ch.lastPageRead && remoteTs >= ch.dateFetch
                        if (needReadUpdate || needPageUpdate) {
                            updates += ChapterUpdate(
                                id = ch.id,
                                read = if (remoteCompleted) true else null,
                                lastPageRead = if (needPageUpdate) remotePageIdx.toLong() else null,
                            )
                        }
                    }

                    if (updates.isNotEmpty()) {
                        chapterRepository.updateAll(updates)
                    }

                    val summary = NoxMangaSyncSummary(
                        syncedFromSiteCount = updates.size,
                        lastSyncedAtMs = System.currentTimeMillis(),
                        resumeChapterTitle = bestResumeItem?.chapterDisplayNumber?.takeIf {
                            it.isNotBlank()
                        }?.let { display ->
                            val clean = display.trim()
                            when {
                                clean.equals("Prólogo", ignoreCase = true) ||
                                    clean.equals("Prologo", ignoreCase = true) ||
                                    clean.equals("Epílogo", ignoreCase = true) ||
                                    clean.equals("Epilogo", ignoreCase = true) ||
                                    clean.startsWith("Capítulo", ignoreCase = true) -> clean
                                else -> "Capítulo $clean"
                            }
                        },
                        resumePage = bestResumeItem?.page,
                    )
                    mangaSyncMap.getOrPut(manga.id) { MutableStateFlow(summary) }.value = summary
                }
            }
        }
    }

    /**
     * Manual read/unread changes sync reading state ONLY — never triggers XP claims.
     */
    fun onChaptersManualReadStatus(read: Boolean, chapters: List<Chapter>) {
        if (_session.value == null || chapters.isEmpty() || !isProgressSyncEnabled()) return
        scope.launch {
            val nowIso = Instant.now().toString()
            val ops = chapters.mapNotNull { ch ->
                val uuid = extractChapterUuid(ch.url) ?: return@mapNotNull null
                NoxPendingSyncOp(
                    id = UUID.randomUUID().toString(),
                    chapterId = uuid,
                    page = if (read) (ch.lastPageRead.toInt() + 1).coerceAtLeast(1) else 1,
                    completed = read,
                    action = if (read) "mark_read" else "mark_unread",
                    clientUpdatedAtIso = nowIso,
                )
            }
            if (ops.isNotEmpty()) {
                enqueueAndFlushOps(ops)
            }
        }
    }

    fun onWorkFavoriteChanged(manga: Manga, isFavorite: Boolean) {
        if (!isOfficialProjectNoxSource(manga.source) || _session.value == null) return
        val slug = extractWorkSlug(manga.url) ?: return
        scope.launch {
            runCatching {
                val workResp = executeJsonRequest(
                    url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/work/$slug",
                    method = "GET",
                    authenticated = true,
                )
                val workId = workResp.use { r ->
                    if (!r.isSuccessful) return@launch
                    val body = r.body.string()
                    runCatching { json.decodeFromString<NoxWorkIdResponseDto>(body).id }.getOrNull()
                        ?.takeIf { UUID_REGEX.matches(it) }
                } ?: return@launch

                executeJsonRequest(
                    url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/library",
                    method = "POST",
                    jsonBody = json.encodeToString(
                        NoxLibrarySyncBody(
                            workId = workId,
                            favorite = isFavorite,
                            following = isFavorite,
                            status = if (isFavorite) "READING" else null,
                        ),
                    ),
                    authenticated = true,
                ).close()
            }
        }
    }

    suspend fun clearHistoryRemote(workId: String? = null): Boolean {
        if (_session.value == null) return false
        return runCatching {
            executeJsonRequest(
                url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/history",
                method = "DELETE",
                jsonBody = json.encodeToString(NoxHistoryClearBody(workId = workId, clearAll = workId == null)),
                authenticated = true,
            ).use { resp ->
                if (resp.isSuccessful) {
                    refreshHistory()
                    true
                } else {
                    false
                }
            }
        }.getOrDefault(false)
    }

    // =========================================================================
    // Real Reader Foreground Session + Antifraud XP Engine
    // =========================================================================

    fun onReaderForegroundChanged(foreground: Boolean) {
        isReaderForeground = foreground
        if (foreground) {
            val uuid = activeChapterUuid
            val sessTok = activeSessionToken
            if (uuid != null && sessTok != null && !activeChapterCompletedClaimed) {
                startHeartbeatTicker(uuid, sessTok)
                if (activeReachedLastPage) {
                    val pageToComplete = activeMaxPageSeen.coerceAtLeast(1)
                    val title = activeChapterTitle
                    scope.launch {
                        telemetryMutex.withLock {
                            if (isReaderForeground && activeChapterUuid == uuid &&
                                activeSessionToken == sessTok && !activeChapterCompletedClaimed
                            ) {
                                sendHeartbeatLocked(uuid, sessTok, pageToComplete)
                                attemptCompleteReadingSessionLocked(uuid, sessTok, pageToComplete, title)
                            }
                        }
                    }
                }
            }
        } else {
            heartbeatTickerJob?.cancel()
            readerDelayRetryJob?.cancel()
            val uuid = activeChapterUuid
            val sessTok = activeSessionToken
            val page = activeMaxPageSeen.coerceAtLeast(1)
            val title = activeChapterTitle
            if (activeReachedLastPage && !activeChapterCompletedClaimed && uuid != null && sessTok != null) {
                scope.launch {
                    telemetryMutex.withLock {
                        sendFinalHeartbeatAndCompleteLocked(uuid, sessTok, page, title)
                    }
                }
            }
        }
    }

    fun onReaderClosed() {
        val prevUuid = activeChapterUuid
        val prevToken = activeSessionToken
        val prevPage = activeMaxPageSeen.coerceAtLeast(1)
        val prevTitle = activeChapterTitle
        val shouldFinalize = activeReachedLastPage && !activeChapterCompletedClaimed &&
            prevUuid != null && prevToken != null
        isReaderForeground = false
        resetActiveReaderTelemetry()
        if (shouldFinalize) {
            scope.launch {
                telemetryMutex.withLock {
                    sendFinalHeartbeatAndCompleteLocked(prevUuid!!, prevToken!!, prevPage, prevTitle)
                }
            }
        }
    }

    fun onReaderChapterActive(
        manga: Manga,
        chapterUrl: String,
        chapterTitle: String,
        initialPageIndex: Int,
        totalPages: Int,
        incognito: Boolean,
    ) {
        if (incognito || !isOfficialProjectNoxSource(manga.source) || _session.value == null) {
            resetActiveReaderTelemetry()
            return
        }
        val uuid = extractChapterUuid(chapterUrl) ?: run {
            resetActiveReaderTelemetry()
            return
        }
        if (activeChapterUuid == uuid && activeSessionToken != null) return

        val prevUuid = activeChapterUuid
        val prevToken = activeSessionToken
        val prevPage = activeMaxPageSeen.coerceAtLeast(1)
        val prevTitle = activeChapterTitle
        val finalizePrev = prevUuid != null && prevUuid != uuid &&
            prevToken != null && activeReachedLastPage && !activeChapterCompletedClaimed

        heartbeatTickerJob?.cancel()
        readerDelayRetryJob?.cancel()
        activeChapterUuid = uuid
        activeChapterTitle = chapterTitle
        activeSessionToken = null
        activeTotalPages = totalPages.coerceAtLeast(1)
        activeMaxPageSeen = (initialPageIndex + 1).coerceAtLeast(1)
        activeReachedLastPage = totalPages > 0 && initialPageIndex >= totalPages - 1
        activeChapterCompletedClaimed = false
        pendingCompletePage = if (activeReachedLastPage) activeMaxPageSeen else null
        lastPageProgressSentIdx = -1
        lastHeartbeatSentMs = 0L

        val currSession = _session.value ?: return
        if (!currSession.xpEligible && !currSession.scopes.contains("xp:claim")) return

        scope.launch {
            telemetryMutex.withLock {
                if (finalizePrev && prevUuid != null && prevToken != null) {
                    sendFinalHeartbeatAndCompleteLocked(prevUuid, prevToken, prevPage, prevTitle)
                }
                if (activeChapterUuid != uuid) return@withLock

                val resp = runCatching {
                    executeJsonRequest(
                        url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/reading/session/start",
                        method = "POST",
                        jsonBody = json.encodeToString(
                            NoxReadingStartBody(chapterId = uuid, page = activeMaxPageSeen),
                        ),
                        authenticated = true,
                    )
                }.getOrNull() ?: return@withLock

                resp.use {
                    if (!it.isSuccessful) return@withLock
                    val dto = runCatching {
                        json.decodeFromString<NoxReadingStartResponse>(it.body.string())
                    }.getOrNull()
                    if (dto?.ok == true && dto.sessionToken.isNotBlank() && activeChapterUuid == uuid) {
                        activeSessionToken = dto.sessionToken
                        activeMinDwellSec = dto.minDwellSeconds.coerceAtLeast(30)
                        activeSessionStartedMs = System.currentTimeMillis()
                        val seenPage = activeMaxPageSeen.coerceAtLeast(initialPageIndex + 1)
                        val reachedEndNow = activeReachedLastPage ||
                            (activeTotalPages > 0 && seenPage >= activeTotalPages) ||
                            pendingCompletePage != null

                        if (seenPage > initialPageIndex + 1 || reachedEndNow) {
                            sendHeartbeatLocked(uuid, dto.sessionToken, seenPage)
                        }
                        if (isReaderForeground) {
                            startHeartbeatTicker(uuid, dto.sessionToken)
                        }
                        if (reachedEndNow && !activeChapterCompletedClaimed) {
                            pendingCompletePage = null
                            attemptCompleteReadingSessionLocked(uuid, dto.sessionToken, seenPage, chapterTitle)
                        }
                    }
                }
            }
        }
    }

    fun onReaderPageSelected(
        manga: Manga,
        chapterUrl: String,
        chapterTitle: String,
        pageIndex: Int,
        totalPages: Int,
        incognito: Boolean,
    ) {
        if (incognito || !isOfficialProjectNoxSource(manga.source) || _session.value == null) {
            return
        }
        val uuid = extractChapterUuid(chapterUrl) ?: return
        if (activeChapterUuid != uuid) {
            onReaderChapterActive(manga, chapterUrl, chapterTitle, pageIndex, totalPages, incognito)
        } else if (!isReaderForeground) {
            return
        }

        val humanPage = pageIndex + 1
        if (totalPages > 0) {
            activeTotalPages = totalPages
        }
        if (humanPage > activeMaxPageSeen) {
            activeMaxPageSeen = humanPage
        }
        val isLastPage = activeTotalPages > 0 && pageIndex >= activeTotalPages - 1
        if (isLastPage) {
            activeReachedLastPage = true
        }

        // 1. Progress sync (every 3 pages, first page, or final page) — NEVER awards XP
        val shouldSyncProgress = isProgressSyncEnabled() && (
            lastPageProgressSentIdx == -1 ||
                isLastPage ||
                kotlin.math.abs(pageIndex - lastPageProgressSentIdx) >= 3
            )
        if (shouldSyncProgress) {
            lastPageProgressSentIdx = pageIndex
            scope.launch {
                enqueueAndFlushOps(
                    listOf(
                        NoxPendingSyncOp(
                            id = "${uuid}_p${humanPage}_${if (isLastPage) 1 else 0}",
                            chapterId = uuid,
                            page = humanPage,
                            completed = isLastPage,
                            action = "progress",
                            clientUpdatedAtIso = Instant.now().toString(),
                        ),
                    ),
                )
            }
        }

        // 2. Active foreground reading session heartbeat / completion
        val sessTok = activeSessionToken
        if (sessTok == null) {
            if (isLastPage) {
                pendingCompletePage = activeMaxPageSeen
            }
            return
        }
        val now = System.currentTimeMillis()
        if (now - lastHeartbeatSentMs >= 6_000L || isLastPage) {
            lastHeartbeatSentMs = now
            val pageToReport = activeMaxPageSeen.coerceAtLeast(humanPage)
            scope.launch {
                telemetryMutex.withLock {
                    if (activeChapterUuid != uuid) return@withLock
                    sendHeartbeatLocked(uuid, sessTok, pageToReport)
                    if ((isLastPage || activeReachedLastPage) && !activeChapterCompletedClaimed) {
                        attemptCompleteReadingSessionLocked(uuid, sessTok, pageToReport, chapterTitle)
                    }
                }
            }
        }
    }

    private fun startHeartbeatTicker(chapterUuid: String, sessionToken: String) {
        heartbeatTickerJob?.cancel()
        heartbeatTickerJob = scope.launch {
            while (
                isActive &&
                isReaderForeground &&
                activeChapterUuid == chapterUuid &&
                activeSessionToken == sessionToken &&
                !activeChapterCompletedClaimed
            ) {
                delay(7_000L)
                if (!isActive || !isReaderForeground || activeChapterUuid != chapterUuid ||
                    activeSessionToken != sessionToken || activeChapterCompletedClaimed
                ) {
                    break
                }
                telemetryMutex.withLock {
                    if (isReaderForeground && activeChapterUuid == chapterUuid &&
                        activeSessionToken == sessionToken && !activeChapterCompletedClaimed &&
                        System.currentTimeMillis() - lastHeartbeatSentMs >= 6_000L
                    ) {
                        sendHeartbeatLocked(chapterUuid, sessionToken, activeMaxPageSeen.coerceAtLeast(1))
                    }
                }
            }
        }
    }

    private suspend fun sendHeartbeatLocked(chapterUuid: String, sessionToken: String, page: Int) {
        lastHeartbeatSentMs = System.currentTimeMillis()
        runCatching {
            executeJsonRequest(
                url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/reading/session/heartbeat",
                method = "POST",
                jsonBody = json.encodeToString(
                    NoxReadingHeartbeatBody(chapterId = chapterUuid, sessionToken = sessionToken, page = page),
                ),
                authenticated = true,
            ).close()
        }
    }

    private suspend fun sendFinalHeartbeatAndCompleteLocked(
        chapterUuid: String,
        sessionToken: String,
        page: Int,
        chapterTitle: String,
    ) {
        sendHeartbeatLocked(chapterUuid, sessionToken, page)
        val resp = runCatching {
            executeJsonRequest(
                url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/reading/session/complete",
                method = "POST",
                jsonBody = json.encodeToString(
                    NoxReadingCompleteBody(chapterId = chapterUuid, sessionToken = sessionToken, page = page),
                ),
                authenticated = true,
            )
        }.getOrNull() ?: return
        val result = resp.use {
            if (!it.isSuccessful) return
            runCatching { json.decodeFromString<NoxReadingCompleteResponse>(it.body.string()) }.getOrNull()
        } ?: return
        if ((result.awarded && result.xpGained > 0) || result.newlyUnlockedAchievements.isNotEmpty()) {
            onRewardConfirmed(chapterUuid, result, chapterTitle)
        }
    }

    private suspend fun attemptCompleteReadingSessionLocked(
        chapterUuid: String,
        sessionToken: String,
        page: Int,
        chapterTitle: String,
    ) {
        if (activeChapterUuid != chapterUuid || activeChapterCompletedClaimed) return

        val resp = runCatching {
            executeJsonRequest(
                url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/reading/session/complete",
                method = "POST",
                jsonBody = json.encodeToString(
                    NoxReadingCompleteBody(chapterId = chapterUuid, sessionToken = sessionToken, page = page),
                ),
                authenticated = true,
            )
        }.getOrNull() ?: return

        val result = resp.use {
            if (!it.isSuccessful) return
            runCatching { json.decodeFromString<NoxReadingCompleteResponse>(it.body.string()) }.getOrNull()
        } ?: return

        if ((result.awarded && result.xpGained > 0) || result.newlyUnlockedAchievements.isNotEmpty()) {
            val markTerminal = result.awarded ||
                (result.reason != "reading_time_not_met" && result.reason != "insufficient_reading_events")
            onRewardConfirmed(chapterUuid, result, chapterTitle, markTerminal = markTerminal)
            if (markTerminal) return
        }

        // If user genuinely arrived at the final page before minimum reading dwell/heartbeats elapsed,
        // keep polling every 7s while they keep the reader open in foreground on the same chapter.
        if ((result.reason == "reading_time_not_met" || result.reason == "insufficient_reading_events") &&
            isReaderForeground
        ) {
            if (readerDelayRetryJob?.isActive == true) return
            readerDelayRetryJob = scope.launch {
                repeat(9) {
                    delay(7_000L)
                    if (!isActive || !isReaderForeground || activeChapterUuid != chapterUuid ||
                        activeChapterCompletedClaimed
                    ) {
                        return@launch
                    }
                    var shouldStop = false
                    telemetryMutex.withLock {
                        if (!isReaderForeground || activeChapterUuid != chapterUuid ||
                            activeChapterCompletedClaimed
                        ) {
                            shouldStop = true
                            return@withLock
                        }
                        val latestPage = activeMaxPageSeen.coerceAtLeast(page)
                        sendHeartbeatLocked(chapterUuid, sessionToken, latestPage)
                        val retryResp = runCatching {
                            executeJsonRequest(
                                url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/reading/session/complete",
                                method = "POST",
                                jsonBody = json.encodeToString(
                                    NoxReadingCompleteBody(
                                        chapterId = chapterUuid,
                                        sessionToken = sessionToken,
                                        page = latestPage,
                                    ),
                                ),
                                authenticated = true,
                            )
                        }.getOrNull()
                        val retryDto = retryResp?.use { rr ->
                            if (rr.isSuccessful) {
                                runCatching {
                                    json.decodeFromString<NoxReadingCompleteResponse>(rr.body.string())
                                }.getOrNull()
                            } else {
                                null
                            }
                        }
                        if (retryDto != null) {
                            if ((retryDto.awarded && retryDto.xpGained > 0) ||
                                retryDto.newlyUnlockedAchievements.isNotEmpty()
                            ) {
                                val markTerminal = retryDto.awarded ||
                                    (
                                        retryDto.reason != "reading_time_not_met" &&
                                            retryDto.reason != "insufficient_reading_events"
                                        )
                                onRewardConfirmed(chapterUuid, retryDto, chapterTitle, markTerminal = markTerminal)
                                if (markTerminal) {
                                    shouldStop = true
                                }
                            } else if (retryDto.reason != "reading_time_not_met" &&
                                retryDto.reason != "insufficient_reading_events"
                            ) {
                                activeChapterCompletedClaimed = true
                                shouldStop = true
                            }
                        }
                    }
                    if (shouldStop) return@launch
                }
            }
        } else if (result.reason != "reading_time_not_met" && result.reason != "insufficient_reading_events") {
            // Terminal states: already_awarded, cooldown_active, hourly_limit_reached, daily_limit_reached
            activeChapterCompletedClaimed = true
            heartbeatTickerJob?.cancel()
        }
    }

    private fun onRewardConfirmed(
        chapterUuid: String,
        result: NoxReadingCompleteResponse,
        chapterTitle: String,
        markTerminal: Boolean = true,
    ) {
        if (markTerminal && activeChapterUuid == chapterUuid) {
            activeChapterCompletedClaimed = true
            heartbeatTickerJob?.cancel()
            readerDelayRetryJob?.cancel()
        }
        vault.loadSession()?.let { current ->
            val patched = current.copy(
                xp = result.currentXp.coerceAtLeast(current.xp),
                seasonXp = result.seasonXp.coerceAtLeast(current.seasonXp),
                lifetimeXp = result.lifetimeXp.coerceAtLeast(current.lifetimeXp),
                level = result.level.coerceAtLeast(1),
                progressPercent = result.progressPercent.coerceIn(0, 100),
                xpNeededForNext = result.xpNeededForNext.coerceAtLeast(0L),
                rankPosition = result.rankPosition ?: current.rankPosition,
                lastSyncedEpochMs = System.currentTimeMillis(),
            )
            vault.saveSession(patched)
            _session.value = patched
        }
        _rewardEvents.tryEmit(
            NoxRewardFeedback(
                chapterTitle = chapterTitle,
                xpGained = result.xpGained,
                level = result.level,
                leveledUp = result.leveledUp,
                progressPercent = result.progressPercent,
                rankPosition = result.rankPosition,
                achievements = result.newlyUnlockedAchievements,
            ),
        )
        scope.launch {
            refreshProfile()
            if (result.newlyUnlockedAchievements.isNotEmpty()) {
                refreshAchievements()
            }
        }
    }

    private fun resetActiveReaderTelemetry() {
        heartbeatTickerJob?.cancel()
        readerDelayRetryJob?.cancel()
        activeChapterUuid = null
        activeChapterTitle = ""
        activeSessionToken = null
        activeMaxPageSeen = 1
        activeTotalPages = 1
        activeReachedLastPage = false
        activeChapterCompletedClaimed = false
        pendingCompletePage = null
    }

    // =========================================================================
    // Offline-Resilient Sync Queue
    // =========================================================================

    private suspend fun enqueueAndFlushOps(newOps: List<NoxPendingSyncOp>) {
        syncQueueMutex.withLock {
            val existing = vault.loadSyncQueue().toMutableList()
            for (op in newOps) {
                existing.removeAll { it.chapterId == op.chapterId && it.action == op.action }
                existing.add(op)
            }
            vault.saveSyncQueue(existing)
            _pendingSyncCount.value = existing.size
        }
        flushOfflineQueue()
    }

    suspend fun flushOfflineQueue() {
        if (_session.value == null) return
        syncQueueMutex.withLock {
            val current = vault.loadSyncQueue()
            if (current.isEmpty()) {
                _pendingSyncCount.value = 0
                return
            }

            val batch = current.take(25)
            val body = json.encodeToString(
                NoxProgressBatchBody(
                    events = batch.map {
                        NoxProgressEventBody(
                            chapterId = it.chapterId,
                            page = it.page,
                            completed = it.completed,
                            action = it.action,
                            clientUpdatedAt = it.clientUpdatedAtIso,
                            clientEventId = it.id,
                        )
                    },
                ),
            )

            val resp = runCatching {
                executeJsonRequest(
                    url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/progress",
                    method = "POST",
                    jsonBody = body,
                    authenticated = true,
                )
            }.getOrNull() ?: return

            resp.use {
                when {
                    it.isSuccessful -> {
                        val bodyText = it.body.string()
                        val parsed = runCatching {
                            json.decodeFromString<NoxProgressBatchResponseDto>(bodyText)
                        }.getOrNull()
                        val remaining = if (parsed != null && parsed.results.size == batch.size) {
                            val failedInBatch = batch.filterIndexed { idx, _ ->
                                val item = parsed.results[idx]
                                !item.ok && item.status !in listOf(400, 403, 404)
                            }
                            failedInBatch + current.drop(batch.size)
                        } else {
                            current.drop(batch.size)
                        }
                        vault.saveSyncQueue(remaining)
                        _pendingSyncCount.value = remaining.size
                    }
                    it.code == 400 || it.code == 403 || it.code == 404 -> {
                        val remaining = current.drop(batch.size)
                        vault.saveSyncQueue(remaining)
                        _pendingSyncCount.value = remaining.size
                    }
                }
            }
        }
    }

    // =========================================================================
    // Secure OkHttp Execution & Token Refresh Rotation
    // =========================================================================

    private suspend fun executeJsonRequest(
        url: String,
        method: String,
        jsonBody: String? = null,
        authenticated: Boolean,
    ): Response {
        require(url.startsWith("https://projectschicksal.org/")) { "Domínio não autorizado." }

        val tokenToUse = if (authenticated) {
            if (isExpiringSoon()) refreshAccessToken() else vault.loadSession()?.accessToken
        } else {
            null
        }

        val req = buildRequest(url, method, jsonBody, tokenToUse)
        val firstResp = apiClient.newCall(req).await()
        if (authenticated && firstResp.code == 401 && tokenToUse != null) {
            val newToken = refreshAccessToken(failedToken = tokenToUse)
            if (newToken != null) {
                firstResp.close()
                return apiClient.newCall(buildRequest(url, method, jsonBody, newToken)).await()
            }
        }
        return firstResp
    }

    private fun buildRequest(url: String, method: String, jsonBody: String?, token: String?): Request {
        val builder = Request.Builder()
            .url(url)
            .cacheControl(CacheControl.FORCE_NETWORK)
            .header("Accept", "application/json")
            .removeHeader("Origin")
            .removeHeader("Referer")
        if (!token.isNullOrBlank()) {
            builder.header("Authorization", "Bearer $token")
        }
        return when (method) {
            "POST" -> builder.post((jsonBody ?: "{}").toRequestBody(jsonMediaType)).build()
            "DELETE" -> builder.delete(jsonBody?.toRequestBody(jsonMediaType)).build()
            else -> builder.get().build()
        }
    }

    private fun isExpiringSoon(): Boolean {
        val exp = vault.loadSession()?.expiresAtEpochMs ?: return false
        return exp > 0L && System.currentTimeMillis() + 120_000L >= exp
    }

    fun currentAccessTokenForInterceptor(): String? {
        val current = _session.value ?: return null
        if (current.accessToken.isBlank()) return null
        val expMs = current.expiresAtEpochMs
        if (expMs > 0L && System.currentTimeMillis() > expMs - 30_000L && current.refreshToken.isNotBlank()) {
            scope.launch { refreshAccessToken(current.accessToken) }
        }
        return current.accessToken
    }

    fun refreshAccessTokenBlocking(failedToken: String? = null): String? {
        return runBlocking { refreshAccessToken(failedToken) }
    }

    private suspend fun refreshAccessToken(failedToken: String? = null): String? = refreshMutex.withLock {
        val current = vault.loadSession() ?: return@withLock null
        if (failedToken != null && current.accessToken != failedToken && current.accessToken.isNotBlank()) {
            return@withLock current.accessToken
        }
        val refresh = current.refreshToken
        if (refresh.isBlank()) return@withLock null

        val resp = runCatching {
            apiClient.newCall(
                buildRequest(
                    url = "${ProjectNoxConstants.OFFICIAL_SITE_URL}/api/mihon/v1/auth/refresh",
                    method = "POST",
                    jsonBody = json.encodeToString(NoxRefreshRequest(refresh)),
                    token = null,
                ),
            ).await()
        }.getOrNull() ?: return@withLock null

        resp.use {
            if (!it.isSuccessful) {
                if (it.code == 401 || it.code == 403) {
                    clearLocalSession(preserveQueue = true)
                }
                return@withLock null
            }
            val dto = runCatching { json.decodeFromString<NoxTokenResponse>(it.body.string()) }.getOrNull()
            if (dto == null || !dto.ok || dto.accessToken.isBlank()) return@withLock null
            val rotated = current.copy(
                accessToken = dto.accessToken,
                refreshToken = dto.refreshToken.ifBlank { refresh },
                expiresAtEpochMs = parseEpochMs(dto.expiresAt, dto.expiresIn),
                scopes = dto.scopes.ifEmpty { current.scopes },
            )
            vault.saveSession(rotated)
            _session.value = rotated
            rotated.accessToken
        }
    }

    private fun extractWorkSlug(url: String): String? {
        val clean = url.substringBefore("?").substringBefore("#").trimEnd('/')
        val slug = if (clean.contains("/obra/")) {
            clean.substringAfter("/obra/").substringBefore("/")
        } else {
            clean.substringAfterLast("/")
        }
        return slug.takeIf { it.isNotBlank() }
    }

    private fun extractChapterUuid(url: String): String? {
        val candidate = url.substringBefore("|").trim()
        return candidate.takeIf { UUID_REGEX.matches(it) }
            ?: UUID_FIND_REGEX.find(url)?.value
    }

    private fun parseEpochMs(iso: String, expiresInSec: Long): Long {
        if (iso.isNotBlank()) {
            runCatching { return Instant.parse(iso).toEpochMilli() }
        }
        return if (expiresInSec > 0L) System.currentTimeMillis() + expiresInSec * 1000L else 0L
    }

    private fun parseIsoMs(iso: String?): Long {
        if (iso.isNullOrBlank()) return 0L
        return runCatching { Instant.parse(iso).toEpochMilli() }.getOrDefault(0L)
    }

    companion object {
        internal const val PREF_HEADER_EXPANDED = "pref_nox_header_expanded"
        internal const val PREF_ADULT_ENABLED = "pref_show_adult_18"
        private const val LEGACY_PREF_CATALOG_MODE = "pref_catalog_mode"
        internal const val HOST_PROTOCOL_VERSION = 2
        internal const val PREF_NOX_HOST_PROTOCOL_VERSION = "pref_nox_host_protocol_version"
        internal const val PREF_NOX_HOST_BASE_URL = "pref_nox_host_base_url"
        internal const val PREF_NOX_HOST_SESSION_EPOCH = "pref_nox_host_session_epoch"
        internal const val PREF_NOX_HOST_LOGOUT_NONCE = "pref_nox_host_logout_nonce"
        internal const val PREF_NOX_HOST_SESSION_ACTIVE = "pref_nox_host_session_active"
        internal const val PREF_NOX_HOST_USER_ID = "pref_nox_host_user_id"
        internal const val PREF_NOX_HOST_AGE_STATUS = "pref_nox_host_age_status"
        internal const val PREF_NOX_HOST_XP_ELIGIBLE = "pref_nox_host_xp_eligible"
        internal const val PREF_NOX_HOST_XP_REASON = "pref_nox_host_xp_reason"
        internal const val PREF_NOX_HOST_DISPLAY_NAME = "pref_nox_host_display_name"
        internal const val PREF_NOX_HOST_USERNAME = "pref_nox_host_username"
        internal const val PREF_NOX_HOST_AVATAR_URL = "pref_nox_host_avatar_url"
        internal const val PREF_NOX_HOST_AVATAR_CROP_X = "pref_nox_host_avatar_crop_x"
        internal const val PREF_NOX_HOST_AVATAR_CROP_Y = "pref_nox_host_avatar_crop_y"
        internal const val PREF_NOX_HOST_AVATAR_CROP_ZOOM = "pref_nox_host_avatar_crop_zoom"
        internal const val PREF_NOX_HOST_BANNER_URL = "pref_nox_host_banner_url"
        internal const val PREF_NOX_HOST_BANNER_CROP_X = "pref_nox_host_banner_crop_x"
        internal const val PREF_NOX_HOST_BANNER_CROP_Y = "pref_nox_host_banner_crop_y"
        internal const val PREF_NOX_HOST_BANNER_CROP_ZOOM = "pref_nox_host_banner_crop_zoom"
        internal const val PREF_NOX_HOST_FRAME_NAME = "pref_nox_host_frame_name"
        internal const val PREF_NOX_HOST_FRAME_COLOR = "pref_nox_host_frame_color"
        internal const val PREF_NOX_HOST_EQUIPPED_TITLE = "pref_nox_host_equipped_title"
        internal const val PREF_NOX_HOST_LEVEL = "pref_nox_host_level"
        internal const val PREF_NOX_HOST_SEASON_XP = "pref_nox_host_season_xp"
        internal const val PREF_NOX_HOST_PROGRESS_PERCENT = "pref_nox_host_progress_percent"
        internal const val PREF_NOX_HOST_UNLOCKED_ACH = "pref_nox_host_unlocked_ach"
        internal const val PREF_NOX_HOST_TOTAL_ACH = "pref_nox_host_total_ach"
        internal const val PREF_NOX_HOST_RANK = "pref_nox_host_rank"
        private const val EXT_KEY_ENCRYPTED_SESSION = "__APP_STATE_nox_enc_session_v1"
        private const val EXT_LEGACY_KEY_ENCRYPTED_SESSION = "__PRIVATE_nox_enc_session_v1"
        private val LEGACY_ADULT_ON_MODES = setOf(
            "adult",
            "only_adult",
            "somente adulto",
            "apenas +18",
            "apenas conteúdo adulto (+18)",
            "all",
            "todos",
        )
        private val UUID_REGEX = Regex("^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$")
        private val UUID_FIND_REGEX =
            Regex("[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}")
        private const val MIHON_API_PREFIX = "/api/mihon/"

        internal fun isSiteSessionCookieName(name: String): Boolean {
            val lower = name.trim().lowercase()
            return lower == "nox-auth-token" ||
                lower.startsWith("nox-auth-token.") ||
                (lower.startsWith("sb-") && lower.contains("-auth-token"))
        }

        internal fun buildNoxApiClient(baseClient: OkHttpClient): OkHttpClient {
            val delegateJar = baseClient.cookieJar
            val filteredJar = object : CookieJar {
                override fun loadForRequest(url: HttpUrl): List<Cookie> {
                    val cookies = delegateJar.loadForRequest(url)
                    return if (url.encodedPath.startsWith(MIHON_API_PREFIX)) {
                        cookies.filterNot { isSiteSessionCookieName(it.name) }
                    } else {
                        cookies
                    }
                }

                override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
                    if (!url.encodedPath.startsWith(MIHON_API_PREFIX)) {
                        delegateJar.saveFromResponse(url, cookies)
                    }
                }
            }
            return baseClient.newBuilder()
                .cookieJar(filteredJar)
                .addInterceptor { chain ->
                    val orig = chain.request()
                    if (orig.url.encodedPath.startsWith(MIHON_API_PREFIX)) {
                        val cleaned = orig.newBuilder()
                            .removeHeader("Origin")
                            .removeHeader("Referer")
                            .build()
                        chain.proceed(cleaned)
                    } else {
                        chain.proceed(orig)
                    }
                }
                .build()
        }
    }
}
