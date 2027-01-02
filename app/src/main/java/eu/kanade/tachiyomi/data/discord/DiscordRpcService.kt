// Adapted from Komikku (commits 0fa21a3d, 50be1bfb, 74187f56, 1c5e2595) and Animiru.
package eu.kanade.tachiyomi.data.discord

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.discord.DiscordPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import java.util.concurrent.atomic.AtomicLong

data class DiscordRpcLiveStatus(
    val gatewayStatus: DiscordGatewayStatus = DiscordGatewayStatus.DISCONNECTED,
    val lastPublishedDetails: String = "",
    val lastPublishedState: String = "",
    val lastPublishedAtMs: Long = 0L,
    val lastError: String? = null,
)

/**
 * Foreground service maintaining the active Discord Gateway WebSocket presence session,
 * aligned with Komikku's `DiscordRPCService` fixes (early startForeground, ordered updates,
 * non-destructive rejection handling, isolated asset resolution, and START_NOT_STICKY).
 */
class DiscordRpcService : Service() {

    private val preferences: DiscordPreferences by injectLazy()
    private var lastStartId: Int = 0

    override fun onCreate() {
        super.onCreate()
        // Always enter foreground immediately (Android 12-17 contract: avoids FGS timeout crash).
        startForegroundNotification()

        val token = DiscordAccountStore.getActiveToken(preferences)
        if (token.isBlank() || !preferences.enabled().get()) {
            logcat(LogPriority.INFO) { "[$TAG] Stopping service: missing account token or RPC disabled" }
            _liveStatus.value = DiscordRpcLiveStatus(gatewayStatus = DiscordGatewayStatus.DISCONNECTED)
            stopSelf()
            return
        }

        if (token == rejectedToken) {
            logcat(LogPriority.WARN) { "[$TAG] Skipping start: token was previously rejected by Discord" }
            stopSelf()
            return
        }

        initOrRestartClient()
        dispatchRememberedActivity()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        lastStartId = startId
        when (intent?.action) {
            ACTION_STOP -> {
                closeClient()
                stopSelf(startId)
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                closeClient()
                rejectedToken = null
                if (!preferences.enabled().get() || DiscordAccountStore.getActiveToken(preferences).isBlank()) {
                    stopSelf(startId)
                    return START_NOT_STICKY
                }
                initOrRestartClient()
                dispatchRememberedActivity()
            }
            ACTION_UPDATE, null -> {
                initOrRestartClientIfNeeded()
                dispatchRememberedActivity()
            }
            ACTION_CLEAR -> {
                clearActivityAsync()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        applicationContext.cancelNotification(Notifications.ID_DISCORD_RPC)
        closeClient()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onTimeout(startId: Int, fgsType: Int) {
        logcat(LogPriority.WARN) { "[$TAG] Foreground service timeout reached (fgsType=$fgsType); stopping cleanly" }
        closeClient()
        stopSelf(startId)
    }

    private fun startForegroundNotification() {
        val stopIntent = NotificationReceiver.stopDiscordRpcPendingBroadcast(this)
        val builder = notificationBuilder(Notifications.CHANNEL_DISCORD_RPC) {
            setSmallIcon(R.drawable.ic_nox_notification)
            setColor(0xFF5865F2.toInt())
            setLargeIcon(BitmapFactory.decodeResource(resources, R.drawable.ic_nox_logo_transparent))
            setContentTitle(getString(R.string.app_name))
            setContentText("Discord Rich Presence ativo")
            addAction(R.drawable.ic_close_24dp, getString(R.string.action_cancel), stopIntent)
            setAutoCancel(false)
            setOngoing(true)
            setUsesChronometer(true)
        }
        startForeground(Notifications.ID_DISCORD_RPC, builder.build())
    }

    private fun resolveStatusString(): String {
        return when (preferences.discordStatus().get()) {
            -1 -> "dnd"
            0 -> "idle"
            else -> "online"
        }
    }

    private fun initOrRestartClientIfNeeded() {
        if (rpcClient == null) {
            initOrRestartClient()
        } else {
            rpcClient?.status = resolveStatusString()
        }
    }

    private fun initOrRestartClient() {
        val token = DiscordAccountStore.getActiveToken(preferences)
        if (token.isBlank()) {
            stopSelf(lastStartId)
            return
        }
        if (token == rejectedToken) {
            stopSelf(lastStartId)
            return
        }
        val createdToken = token
        var createdRef: DiscordRpcClient? = null
        val client = DiscordRpcClient(
            tokenProvider = { DiscordAccountStore.getActiveToken(preferences) },
            status = resolveStatusString(),
            onFatalAuthFailure = { code, reason ->
                ContextCompat.getMainExecutor(this).execute {
                    if (rpcClient !== createdRef) return@execute
                    // Preserve the saved account (Komikku parity) instead of silently deleting it.
                    rejectedToken = createdToken
                    _liveStatus.value = _liveStatus.value.copy(
                        gatewayStatus = DiscordGatewayStatus.AUTH_REJECTED,
                        lastError = "HTTP/WS $code${if (reason.isNotBlank()) ": $reason" else ""}",
                    )
                    logcat(LogPriority.WARN) { "[$TAG] Discord rejected session code=$code" }
                    Toast.makeText(
                        applicationContext,
                        if (code == DiscordGatewayWebSocket.CLOSE_AUTHENTICATION_FAILED) {
                            if (reason.contains("Token ausente", ignoreCase = true)) {
                                "Sessão do Discord ausente ou ilegível (pode ocorrer após restauração). Reconecte sua conta nas configurações do Discord."
                            } else {
                                "Discord recusou a sessão (4004). Reconecte sua conta nas configurações do Discord."
                            }
                        } else {
                            "Discord recusou a conexão Rich Presence (código $code)."
                        },
                        Toast.LENGTH_LONG,
                    ).show()
                    stopSelf(lastStartId)
                }
            },
        )
        createdRef = client
        rpcClient = client
        statusObserverJob?.cancel()
        statusObserverJob = rpcScope.launch {
            client.gatewayStatus.collectLatest { gw ->
                if (rpcClient !== client) return@collectLatest
                _liveStatus.value = _liveStatus.value.copy(
                    gatewayStatus = gw,
                    lastError = if (gw == DiscordGatewayStatus.READY) null else client.lastError.value,
                )
            }
        }
    }

    private fun closeClient() {
        statusObserverJob?.cancel()
        statusObserverJob = null
        val old = rpcClient
        rpcClient = null
        old?.closeRPC()
        if (_liveStatus.value.gatewayStatus != DiscordGatewayStatus.AUTH_REJECTED) {
            _liveStatus.value = _liveStatus.value.copy(
                gatewayStatus = DiscordGatewayStatus.DISCONNECTED,
                lastPublishedDetails = "",
                lastPublishedState = "",
                lastPublishedAtMs = 0L,
            )
        } else {
            _liveStatus.value = _liveStatus.value.copy(
                lastPublishedDetails = "",
                lastPublishedState = "",
                lastPublishedAtMs = 0L,
            )
        }
    }

    private fun dispatchRememberedActivity() {
        val pending = pendingActivity ?: return
        dispatchActivityAsync(
            activity = pending.activity,
            sinceMs = pending.sinceMs,
            order = pending.order,
            rawCoverFallback = pending.rawCoverFallback,
        )
    }

    private fun dispatchActivityAsync(
        activity: Activity,
        sinceMs: Long?,
        order: Long,
        rawCoverFallback: String?,
    ) {
        val client = rpcClient ?: return
        val prefs = preferences
        rpcScope.launch {
            val resolver = runCatching {
                DiscordExternalAssetResolver(
                    applicationId = DiscordOAuthClient.resolveRpcApplicationId(prefs.applicationId().get()),
                    tokenProvider = { DiscordAccountStore.getActiveToken(prefs) },
                    client = Injekt.get<NetworkHelper>().client,
                )
            }.getOrNull()

            // Resolve the Project Nox logo independently so a broken cover never strips it.
            val resolvedLogo = resolver?.resolveSingleAssetUri(DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL)
                ?.takeIf { it.startsWith("mp:") }

            val requestedLarge = activity.assets?.largeImage?.trim()
            val resolvedLarge = when {
                requestedLarge.isNullOrBlank() -> resolvedLogo
                requestedLarge.startsWith("mp:") -> requestedLarge
                requestedLarge == DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL -> resolvedLogo
                else -> {
                    val primary = resolver?.resolveSingleAssetUri(requestedLarge)?.takeIf { it.startsWith("mp:") }
                    if (primary != null) {
                        primary
                    } else if (!rawCoverFallback.isNullOrBlank() &&
                        rawCoverFallback != requestedLarge &&
                        !DiscordCoverFraming.isTelegramPrivateUrl(rawCoverFallback)
                    ) {
                        resolver?.resolveSingleAssetUri(rawCoverFallback)?.takeIf { it.startsWith("mp:") } ?: resolvedLogo
                    } else {
                        resolvedLogo
                    }
                }
            }

            val requestedSmall = activity.assets?.smallImage?.trim()
            val resolvedSmall = when {
                requestedSmall.isNullOrBlank() -> null
                requestedSmall.startsWith("mp:") -> requestedSmall
                requestedSmall == DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL -> resolvedLogo
                else -> resolver?.resolveSingleAssetUri(requestedSmall)?.takeIf { it.startsWith("mp:") } ?: resolvedLogo
            }

            val updatedAssets = if (resolvedLarge != null) {
                val isLargeEqualToLogo = resolvedLogo != null && resolvedLarge == resolvedLogo
                Activity.Assets(
                    largeImage = resolvedLarge,
                    largeText = activity.assets?.largeText,
                    smallImage = if (isLargeEqualToLogo) null else resolvedSmall,
                    smallText = if (isLargeEqualToLogo || resolvedSmall == null) null else activity.assets?.smallText ?: "Project Nox",
                )
            } else {
                null
            }

            presenceLock.withLock {
                if (!tryApplyOrder(order)) return@withLock
                if (rpcClient !== client) return@withLock
                val finalActivity = activity.copy(assets = updatedAssets)
                val sent = client.updateRPC(finalActivity, since = sinceMs)
                if (sent) {
                    _liveStatus.value = _liveStatus.value.copy(
                        gatewayStatus = client.gatewayStatus.value,
                        lastPublishedDetails = finalActivity.details.orEmpty(),
                        lastPublishedState = finalActivity.state.orEmpty(),
                        lastPublishedAtMs = System.currentTimeMillis(),
                        lastError = null,
                    )
                } else {
                    _liveStatus.value = _liveStatus.value.copy(
                        gatewayStatus = client.gatewayStatus.value,
                        lastError = client.lastError.value ?: "Falha ao enviar presença ao Gateway",
                    )
                }
            }
        }
    }

    private fun clearActivityAsync() {
        val client = rpcClient ?: return
        val order = nextOrder()
        rpcScope.launch {
            presenceLock.withLock {
                if (!tryApplyOrder(order)) return@withLock
                if (rpcClient !== client) return@withLock
                client.clearActivity()
                _liveStatus.value = _liveStatus.value.copy(
                    lastPublishedDetails = "",
                    lastPublishedState = "",
                    lastPublishedAtMs = 0L,
                )
            }
        }
    }

    private data class PendingPresence(
        val activity: Activity,
        val sinceMs: Long?,
        val order: Long,
        val rawCoverFallback: String?,
    )

    companion object {
        private const val TAG = "DiscordRpcService"
        private const val ACTION_UPDATE = "eu.kanade.tachiyomi.DISCORD_RPC_UPDATE"
        private const val ACTION_RESTART = "eu.kanade.tachiyomi.DISCORD_RPC_RESTART"
        private const val ACTION_STOP = "eu.kanade.tachiyomi.DISCORD_RPC_STOP"
        private const val ACTION_CLEAR = "eu.kanade.tachiyomi.DISCORD_RPC_CLEAR"

        private val handler = Handler(Looper.getMainLooper())
        private val job = SupervisorJob()
        private val rpcScope = CoroutineScope(Dispatchers.IO + job)
        private val presenceLock = Mutex()
        private val lastRequestedOrder = AtomicLong(0L)
        private val lastAppliedOrder = AtomicLong(0L)

        private val _liveStatus = MutableStateFlow(DiscordRpcLiveStatus())
        val liveStatus: StateFlow<DiscordRpcLiveStatus> = _liveStatus.asStateFlow()

        @Volatile
        private var rpcClient: DiscordRpcClient? = null

        @Volatile
        private var statusObserverJob: Job? = null

        @Volatile
        private var pendingActivity: PendingPresence? = null

        @Volatile
        private var rejectedToken: String? = null

        @Volatile
        private var sinceMs: Long = System.currentTimeMillis()

        private fun nextOrder(): Long = lastRequestedOrder.incrementAndGet()

        private fun tryApplyOrder(order: Long): Boolean =
            lastAppliedOrder.accumulateAndGet(order, ::maxOf) == order

        fun start(context: Context, preferences: DiscordPreferences = Injekt.get()) {
            handler.removeCallbacksAndMessages(null)
            if (!preferences.enabled().get()) return
            val token = DiscordAccountStore.getActiveToken(preferences)
            if (token.isBlank()) return
            if (token == rejectedToken) {
                logcat(LogPriority.WARN) { "[$TAG] Not starting: token was rejected previously" }
                return
            }
            if (rpcClient != null) return
            sinceMs = System.currentTimeMillis()
            runCatching {
                ContextCompat.startForegroundService(context, Intent(context, DiscordRpcService::class.java))
            }.onFailure {
                logcat(LogPriority.WARN) { "[$TAG] Could not start foreground service: ${it::class.simpleName}" }
            }
        }

        fun publishActivity(
            context: Context,
            activity: Activity,
            startTimestampMs: Long? = null,
            preferences: DiscordPreferences = Injekt.get(),
            rawCoverFallback: String? = null,
        ) {
            if (!preferences.enabled().get()) return
            val token = DiscordAccountStore.getActiveToken(preferences)
            if (token.isBlank() || token == rejectedToken) return
            val order = nextOrder()
            pendingActivity = PendingPresence(
                activity = activity,
                sinceMs = startTimestampMs ?: sinceMs,
                order = order,
                rawCoverFallback = rawCoverFallback,
            )
            if (rpcClient != null) {
                runCatching {
                    val intent = Intent(context, DiscordRpcService::class.java).apply { action = ACTION_UPDATE }
                    context.startService(intent)
                }.onFailure {
                    logcat(LogPriority.WARN) { "[$TAG] Update dispatch skipped: ${it::class.simpleName}" }
                }
            } else {
                start(context, preferences)
            }
        }

        fun clearActivity(context: Context) {
            pendingActivity = null
            if (rpcClient == null) return
            runCatching {
                val intent = Intent(context, DiscordRpcService::class.java).apply { action = ACTION_CLEAR }
                context.startService(intent)
            }
        }

        fun restart(context: Context, preferences: DiscordPreferences = Injekt.get()) {
            rejectedToken = null
            val token = DiscordAccountStore.getActiveToken(preferences)
            if (!preferences.enabled().get() || token.isBlank()) {
                stop(context, delayMs = 0L)
                return
            }
            // If app is already stopped in background, tear down cleanly so next onStart connects fresh.
            val isForeground = runCatching {
                ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
            }.getOrDefault(true)
            if (!isForeground) {
                stopNow(context)
                return
            }
            runCatching {
                val intent = Intent(context, DiscordRpcService::class.java).apply { action = ACTION_RESTART }
                ContextCompat.startForegroundService(context, intent)
            }.onFailure {
                stopNow(context)
                handler.postDelayed({ start(context, preferences) }, 500L)
            }
        }

        private fun stopNow(context: Context) {
            statusObserverJob?.cancel()
            statusObserverJob = null
            val currentRpc = rpcClient
            rpcClient = null
            runCatching { context.stopService(Intent(context, DiscordRpcService::class.java)) }
            currentRpc?.closeRPC()
            if (_liveStatus.value.gatewayStatus != DiscordGatewayStatus.AUTH_REJECTED) {
                _liveStatus.value = _liveStatus.value.copy(
                    gatewayStatus = DiscordGatewayStatus.DISCONNECTED,
                    lastPublishedDetails = "",
                    lastPublishedState = "",
                    lastPublishedAtMs = 0L,
                )
            }
        }

        fun stop(context: Context, delayMs: Long = 30_000L) {
            handler.removeCallbacksAndMessages(null)
            if (delayMs > 0L) {
                handler.postDelayed({ stopNow(context) }, delayMs)
            } else {
                rejectedToken = null
                pendingActivity = null
                stopNow(context)
            }
        }
    }
}