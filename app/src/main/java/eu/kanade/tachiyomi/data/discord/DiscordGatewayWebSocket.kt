// Adapted from Komikku (commit 1c5e2595),
// originally derived from KizzyRPC (https://github.com/dead8309/KizzyRPC) and Saikou.
package eu.kanade.tachiyomi.data.discord

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import logcat.LogPriority
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import tachiyomi.core.common.util.system.logcat
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

enum class DiscordGatewayStatus {
    DISCONNECTED,
    CONNECTING,
    READY,
    RECONNECTING,
    AUTH_REJECTED,
    ERROR,
}

/**
 * Security-hardened Discord Gateway WebSocket client aligned with Komikku `1c5e2595`:
 * - Guards all state under one lock and ignores callbacks from stale sockets.
 * - Remembers `lastPresence` and replays it automatically upon every `READY` after reconnect.
 * - Detects silent dead sockets via `HEARTBEAT_ACK` timeout watchdog.
 * - Never logs authentication tokens, Identify payloads, or raw READY user data.
 * - Stops immediately on fatal close codes (4004, 4010..4014) and invokes [onFatalAuthFailure] once.
 */
class DiscordGatewayWebSocket(
    private val tokenProvider: () -> String,
    private val gatewayUrl: String = DEFAULT_GATEWAY_URL,
    private val httpClient: OkHttpClient = defaultClient,
    private val onFatalAuthFailure: (Int, String) -> Unit = { _, _ -> },
    dispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    @OptIn(ExperimentalSerializationApi::class)
    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
        allowStructuredMapKeys = true
        ignoreUnknownKeys = true
    }

    private val scope = CoroutineScope(SupervisorJob() + dispatcher)
    private val lock = Any()
    private val fatalCallbackInvoked = AtomicBoolean(false)

    private var closed = false
    private var webSocket: WebSocket? = null
    private var connected = false
    private var failedAttempts = 0
    private var heartbeatJob: Job? = null
    private var reconnectJob: Job? = null
    private var lastSeq: Int? = null
    private var lastPresence: Presence? = null

    private val _connectionState = MutableStateFlow(false)
    val connectionState: StateFlow<Boolean> = _connectionState.asStateFlow()

    private val _gatewayStatus = MutableStateFlow(DiscordGatewayStatus.CONNECTING)
    val gatewayStatus: StateFlow<DiscordGatewayStatus> = _gatewayStatus.asStateFlow()

    private val _fatalError = MutableStateFlow<String?>(null)
    val fatalError: StateFlow<String?> = _fatalError.asStateFlow()

    private val _lastError = MutableStateFlow<String?>(null)
    val lastError: StateFlow<String?> = _lastError.asStateFlow()

    init {
        connectInternal()
    }

    private fun connectInternal() {
        synchronized(lock) {
            if (closed) return
            if (failedAttempts == 0) {
                _gatewayStatus.value = DiscordGatewayStatus.CONNECTING
            }
            val req = Request.Builder().url(gatewayUrl).build()
            webSocket = httpClient.newWebSocket(req, Listener())
        }
    }

    private inline fun ifCurrent(ws: WebSocket, block: () -> Unit) {
        synchronized(lock) {
            if (!closed && ws === this.webSocket) block()
        }
    }

    suspend fun sendActivity(presence: Presence): Boolean {
        val sentImmediately = synchronized(lock) {
            if (closed) return false
            lastPresence = presence
            if (connected) {
                sendPresenceLocked(presence)
            } else {
                null
            }
        }
        if (sentImmediately != null) return sentImmediately

        val ready = withTimeoutOrNull(READY_WAIT_TIMEOUT_MS) {
            connectionState.filter { it }.first()
        }
        if (ready != true) {
            logcat(LogPriority.WARN) { "[$TAG] Timed out waiting for Gateway READY before sending presence" }
            return false
        }
        // READY handler already replays lastPresence; verify socket is still connected.
        return synchronized(lock) { !closed && connected }
    }

    private fun sendPresenceLocked(presence: Presence): Boolean {
        val payload = json.encodeToString(
            Presence.Response(
                op = OpCode.PRESENCE_UPDATE.value.toLong(),
                d = presence,
            ),
        )
        val ok = webSocket?.send(payload) == true
        if (!ok) {
            logcat(LogPriority.WARN) { "[$TAG] Failed to enqueue PRESENCE_UPDATE frame" }
        }
        return ok
    }

    fun close() {
        val wsToClose: WebSocket?
        synchronized(lock) {
            if (closed) return
            closed = true
            val wasConnected = connected
            connected = false
            wsToClose = webSocket
            webSocket = null
            lastPresence = null
            heartbeatJob?.cancel()
            reconnectJob?.cancel()
            if (wasConnected && wsToClose != null) {
                runCatching {
                    val offlinePayload = json.encodeToString(
                        Presence.Response(
                            op = OpCode.PRESENCE_UPDATE.value.toLong(),
                            d = Presence(status = "offline", afk = true, activities = emptyList()),
                        ),
                    )
                    wsToClose.send(offlinePayload)
                }
            }
        }
        runCatching { wsToClose?.close(CLOSE_NORMAL, "Client disconnected") }
        _connectionState.value = false
        if (_gatewayStatus.value != DiscordGatewayStatus.AUTH_REJECTED) {
            _gatewayStatus.value = DiscordGatewayStatus.DISCONNECTED
        }
        scope.cancel()
    }

    private fun sendIdentifyLocked(ws: WebSocket) {
        val token = tokenProvider()
            .trim()
            .trim('"')
            .removePrefix("Bearer ")
            .trim()
        if (token.isBlank()) {
            val callback = shutdownForFatalLocked(4004, "Token ausente ou ilegível")
            ws.close(CLOSE_NORMAL, "Missing token")
            if (callback) {
                scope.launch(Dispatchers.IO) {
                    runCatching { onFatalAuthFailure(4004, "Token ausente") }
                    _fatalError.value = "Auth failed (4004)"
                    scope.cancel()
                }
            }
            return
        }
        val payload = json.encodeToString(
            Identity.Response(
                op = OpCode.IDENTIFY.value.toLong(),
                d = Identity(
                    token = token,
                    properties = Identity.Properties(
                        os = "windows",
                        browser = "Chrome",
                        device = "disco",
                    ),
                    compress = false,
                    intents = 0L,
                ),
            ),
        )
        ws.send(payload)
    }

    private fun shutdownForFatalLocked(code: Int, reason: String): Boolean {
        closed = true
        connected = false
        webSocket = null
        lastPresence = null
        heartbeatJob?.cancel()
        reconnectJob?.cancel()
        _connectionState.value = false
        _gatewayStatus.value = DiscordGatewayStatus.AUTH_REJECTED
        _lastError.value = reason.ifBlank { "Auth failed ($code)" }
        return fatalCallbackInvoked.compareAndSet(false, true)
    }

    private fun completeFatalShutdown(code: Int, reason: String) {
        scope.cancel()
        runCatching { onFatalAuthFailure(code, reason) }
        // Publish fatalError only after onFatalAuthFailure completes so observers see callback side effects.
        _fatalError.value = "Auth failed ($code)"
    }

    private fun scheduleReconnectLocked(errorHint: String? = null) {
        if (closed) return
        webSocket = null
        connected = false
        _connectionState.value = false
        _gatewayStatus.value = DiscordGatewayStatus.RECONNECTING
        if (!errorHint.isNullOrBlank()) _lastError.value = errorHint
        heartbeatJob?.cancel()
        if (reconnectJob?.isActive == true) return
        val attempt = failedAttempts
        failedAttempts = (failedAttempts + 1).coerceAtMost(8)
        val delayMs = (RECONNECT_BASE_MS shl attempt.coerceAtMost(4)).coerceAtMost(RECONNECT_MAX_MS)
        logcat(LogPriority.WARN) { "[$TAG] Scheduling reconnect in ${delayMs}ms (attempt=${attempt + 1})" }
        reconnectJob = scope.launch {
            delay(delayMs)
            synchronized(lock) { reconnectJob = null }
            connectInternal()
        }
    }

    private inner class Listener : WebSocketListener() {
        private var heartbeatIntervalMs: Long = 41_250L

        private fun scheduleHeartbeatLocked(ws: WebSocket, now: Boolean = false) {
            val interval = heartbeatIntervalMs.coerceAtLeast(1_000L)
            heartbeatJob?.cancel()
            heartbeatJob = scope.launch {
                if (!now) delay(interval)
                var sentSeq: Int? = null
                var stillCurrent = false
                synchronized(lock) {
                    if (!closed && ws === webSocket) {
                        sentSeq = lastSeq
                        stillCurrent = true
                    }
                }
                if (!stillCurrent) return@launch
                ws.send("{\"op\":1,\"d\":${sentSeq ?: "null"}}")
                delay(interval)
                ifCurrent(ws) {
                    if (isActive) {
                        logcat(LogPriority.WARN) { "[$TAG] Heartbeat ACK timeout; reconnecting" }
                        ws.close(CLOSE_NORMAL, "Heartbeat timeout")
                        scheduleReconnectLocked("Heartbeat ACK timeout")
                    }
                }
            }
        }

        private fun reconnectLocked(ws: WebSocket, reason: String) {
            runCatching { ws.close(CLOSE_NORMAL, "Reconnect") }
            scheduleReconnectLocked(reason)
        }

        override fun onMessage(webSocket: WebSocket, text: String) {
            val frame = runCatching { json.decodeFromString<Res>(text) }.getOrNull() ?: return
            ifCurrent(webSocket) {
                if (frame.s != null) lastSeq = frame.s
                when (frame.op) {
                    OpCode.HELLO.value -> {
                        val interval = frame.d?.jsonObject?.get("heartbeat_interval")?.jsonPrimitive?.longOrNull
                        if (interval != null && interval > 0L) {
                            heartbeatIntervalMs = interval
                        }
                        scheduleHeartbeatLocked(webSocket, now = false)
                        sendIdentifyLocked(webSocket)
                    }
                    OpCode.DISPATCH.value -> {
                        if (frame.t == "READY") {
                            connected = true
                            _connectionState.value = true
                            _gatewayStatus.value = DiscordGatewayStatus.READY
                            _lastError.value = null
                            logcat(LogPriority.INFO) { "[$TAG] Gateway session READY" }
                            lastPresence?.let { sendPresenceLocked(it) }
                        }
                    }
                    OpCode.HEARTBEAT.value -> {
                        scheduleHeartbeatLocked(webSocket, now = true)
                    }
                    OpCode.HEARTBEAT_ACK.value -> {
                        if (connected) failedAttempts = 0
                        scheduleHeartbeatLocked(webSocket, now = false)
                    }
                    OpCode.RECONNECT.value -> {
                        logcat(LogPriority.INFO) { "[$TAG] Gateway requested reconnect" }
                        reconnectLocked(webSocket, "Gateway reconnect requested")
                    }
                    OpCode.INVALID_SESSION.value -> {
                        logcat(LogPriority.WARN) { "[$TAG] Gateway INVALID_SESSION; reconnecting with backoff" }
                        reconnectLocked(webSocket, "Invalid session")
                    }
                }
            }
        }

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            runCatching { webSocket.close(CLOSE_NORMAL, null) }
            var triggerFatal = false
            ifCurrent(webSocket) {
                logcat(LogPriority.WARN) { "[$TAG] Gateway closing code=$code" }
                if (code in FATAL_CLOSE_CODES) {
                    triggerFatal = shutdownForFatalLocked(code, reason)
                } else {
                    scheduleReconnectLocked("Closed ($code)")
                }
            }
            if (triggerFatal) {
                completeFatalShutdown(code, reason)
            }
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            var triggerFatal = false
            ifCurrent(webSocket) {
                logcat(LogPriority.INFO) { "[$TAG] Gateway closed code=$code" }
                if (code in FATAL_CLOSE_CODES) {
                    triggerFatal = shutdownForFatalLocked(code, reason)
                } else {
                    scheduleReconnectLocked("Closed ($code)")
                }
            }
            if (triggerFatal) {
                completeFatalShutdown(code, reason)
            }
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            ifCurrent(webSocket) {
                logcat(LogPriority.WARN) { "[$TAG] Gateway connection failure: ${t::class.simpleName}" }
                scheduleReconnectLocked(t::class.simpleName ?: "Connection failure")
            }
        }
    }

    companion object {
        private const val TAG = "DiscordGateway"
        const val DEFAULT_GATEWAY_URL = "wss://gateway.discord.gg/?encoding=json&v=10"
        private const val CLOSE_NORMAL = 1000
        internal const val CLOSE_AUTHENTICATION_FAILED = 4004
        private const val READY_WAIT_TIMEOUT_MS = 20_000L
        private const val RECONNECT_BASE_MS = 5_000L
        private const val RECONNECT_MAX_MS = 60_000L
        private val FATAL_CLOSE_CODES = setOf(CLOSE_AUTHENTICATION_FAILED, 4010, 4011, 4012, 4013, 4014)

        private val defaultClient by lazy {
            OkHttpClient.Builder()
                .connectTimeout(10, TimeUnit.SECONDS)
                .readTimeout(0, TimeUnit.MILLISECONDS)
                .writeTimeout(10, TimeUnit.SECONDS)
                .build()
        }
    }
}