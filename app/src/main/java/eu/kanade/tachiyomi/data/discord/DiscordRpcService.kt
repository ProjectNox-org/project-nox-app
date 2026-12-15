// Adapted from Komikku (commit 15610e67e4a13e20f104bc515923ddcdc6a92fdc) and Animiru.
package eu.kanade.tachiyomi.data.discord

import android.app.Service
import android.content.Context
import android.content.Intent
import android.graphics.BitmapFactory
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import androidx.core.content.ContextCompat
import eu.kanade.tachiyomi.R
import eu.kanade.tachiyomi.data.notification.NotificationReceiver
import eu.kanade.tachiyomi.data.notification.Notifications
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.util.system.cancelNotification
import eu.kanade.tachiyomi.util.system.notificationBuilder
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.discord.DiscordPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy

/**
 * Foreground service maintaining the active Discord Gateway WebSocket presence session,
 * adapted from Komikku's `DiscordRPCService` without third-party branding or unencrypted tokens.
 */
class DiscordRpcService : Service() {

    private val preferences: DiscordPreferences by injectLazy()

    override fun onCreate() {
        super.onCreate()
        val token = DiscordAccountStore.getActiveToken(preferences)
        if (token.isBlank() || !preferences.enabled().get()) {
            logcat(LogPriority.INFO) { "[$TAG] Stopping service: missing account token or RPC disabled" }
            stopSelf()
            return
        }

        startForegroundNotification()
        initOrRestartClient()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            ACTION_STOP -> {
                closeClient()
                stopSelf()
                return START_NOT_STICKY
            }
            ACTION_RESTART -> {
                closeClient()
                initOrRestartClient()
                pendingActivity?.let { (act, ts) ->
                    dispatchActivityAsync(act, ts)
                }
            }
            ACTION_UPDATE, null -> {
                initOrRestartClientIfNeeded()
                pendingActivity?.let { (act, ts) ->
                    dispatchActivityAsync(act, ts)
                }
            }
            ACTION_CLEAR -> {
                clearActivityAsync()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        applicationContext.cancelNotification(Notifications.ID_DISCORD_RPC)
        closeClient()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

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
            stopSelf()
            return
        }
        rpcClient = DiscordRpcClient(
            tokenProvider = { DiscordAccountStore.getActiveToken(preferences) },
            status = resolveStatusString(),
            onFatalAuthFailure = { _, _ ->
                // Clear invalid credentials cleanly instead of looping forever.
                DiscordAccountStore.getActiveAccount(preferences)?.let { active ->
                    DiscordAccountStore.removeAccount(preferences, active.id)
                }
                preferences.enabled().set(false)
                stopSelf()
            },
        )
    }

    private fun closeClient() {
        rpcClient?.closeRPC()
        rpcClient = null
    }

    private fun dispatchActivityAsync(activity: Activity, sinceMs: Long?) {
        val client = rpcClient ?: return
        val prefs = preferences
        rpcScope.launch {
            val resolvedMap = runCatching {
                val resolver = DiscordExternalAssetResolver(
                    applicationId = DiscordOAuthClient.resolveRpcApplicationId(prefs.applicationId().get()),
                    tokenProvider = { DiscordAccountStore.getActiveToken(prefs) },
                    client = Injekt.get<NetworkHelper>().client,
                )
                resolver.resolveAssetUris(
                    listOf(
                        activity.assets?.largeImage,
                        activity.assets?.smallImage,
                        DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL,
                    ),
                )
            }.getOrDefault(emptyMap())

            val resolvedLogo = resolvedMap[DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL]
                ?.takeIf { it.startsWith("mp:") }
            val requestedLarge = activity.assets?.largeImage?.trim()
            val resolvedLarge = requestedLarge?.let { raw ->
                if (raw.startsWith("mp:")) raw else resolvedMap[raw]
            } ?: resolvedLogo

            val requestedSmall = activity.assets?.smallImage?.trim()
            val resolvedSmall = requestedSmall?.let { raw ->
                if (raw.startsWith("mp:")) raw else resolvedMap[raw]
            } ?: resolvedLogo

            val updatedAssets = if (resolvedLarge != null) {
                val isLargeEqualToLogo = resolvedLogo != null && resolvedLarge == resolvedLogo
                Activity.Assets(
                    largeImage = resolvedLarge,
                    largeText = activity.assets?.largeText,
                    smallImage = if (isLargeEqualToLogo) null else resolvedSmall,
                    smallText = if (isLargeEqualToLogo || resolvedSmall == null) null else activity.assets?.smallText ?: "Project Nox",
                )
            } else {
                // Never pass raw external URLs or unresolved asset keys to Discord Gateway.
                null
            }

            client.updateRPC(activity.copy(assets = updatedAssets), since = sinceMs)
        }
    }

    private fun clearActivityAsync() {
        val client = rpcClient ?: return
        rpcScope.launch {
            client.clearActivity()
        }
    }

    companion object {
        private const val TAG = "DiscordRpcService"
        private const val ACTION_UPDATE = "eu.kanade.tachiyomi.DISCORD_RPC_UPDATE"
        private const val ACTION_RESTART = "eu.kanade.tachiyomi.DISCORD_RPC_RESTART"
        private const val ACTION_STOP = "eu.kanade.tachiyomi.DISCORD_RPC_STOP"
        private const val ACTION_CLEAR = "eu.kanade.tachiyomi.DISCORD_RPC_CLEAR"

        private val handler = Handler(Looper.getMainLooper())
        private val job = SupervisorJob()
        private val rpcScope = CoroutineScope(Dispatchers.IO + job)

        @Volatile
        private var rpcClient: DiscordRpcClient? = null

        @Volatile
        private var pendingActivity: Pair<Activity, Long?>? = null

        @Volatile
        private var sinceMs: Long = System.currentTimeMillis()

        fun start(context: Context, preferences: DiscordPreferences = Injekt.get()) {
            handler.removeCallbacksAndMessages(null)
            if (!preferences.enabled().get()) return
            if (DiscordAccountStore.getActiveToken(preferences).isBlank()) return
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
        ) {
            handler.removeCallbacksAndMessages(null)
            if (!preferences.enabled().get()) return
            if (DiscordAccountStore.getActiveToken(preferences).isBlank()) return
            pendingActivity = activity to (startTimestampMs ?: sinceMs)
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
            if (!preferences.enabled().get() || DiscordAccountStore.getActiveToken(preferences).isBlank()) {
                stop(context, delayMs = 0L)
                return
            }
            runCatching {
                val intent = Intent(context, DiscordRpcService::class.java).apply { action = ACTION_RESTART }
                ContextCompat.startForegroundService(context, intent)
            }
        }

        fun stop(context: Context, delayMs: Long = 15_000L) {
            handler.removeCallbacksAndMessages(null)
            val doStop = {
                pendingActivity = null
                runCatching {
                    val intent = Intent(context, DiscordRpcService::class.java).apply { action = ACTION_STOP }
                    context.startService(intent)
                }
            }
            if (delayMs > 0L) {
                handler.postDelayed({ doStop() }, delayMs)
            } else {
                doStop()
            }
        }
    }
}
