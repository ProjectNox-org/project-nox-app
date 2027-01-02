package eu.kanade.tachiyomi.data.discord

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.OkHttpClient
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.discord.DiscordPreferences
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.io.OutputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.nio.ByteBuffer
import java.security.MessageDigest
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

class NoxRodada034DiscordTest {

    @Test
    fun `social sdk bridge diagnoses missing aar native lib app id and installed discord honestly`() {
        val none = DiscordSocialSdkBridge.diagnose(
            installedDiscordPackage = null,
            applicationId = "",
            detectedClasses = emptyList(),
            isNativeJniLinked = false,
        )
        assertEquals(DiscordSocialSdkStatus.NOT_LINKED, none.status)
        assertFalse(none.isAarLinked)
        assertFalse(none.isNativeJniLinked)
        assertFalse(none.hasOfficialAppId)
        assertTrue(none.missingComponents.contains("discord_partner_sdk.aar"))
        assertTrue(none.missingComponents.contains("libdiscord_partner_sdk.so"))
        assertTrue(none.missingComponents.contains("DISCORD_APPLICATION_ID"))
        assertTrue(none.missingComponents.contains("app Discord oficial"))

        val readyWithApp = DiscordSocialSdkBridge.diagnose(
            installedDiscordPackage = "com.discord",
            applicationId = "123456789012345678",
            detectedClasses = listOf("com.discord.socialsdk.DiscordSocialSdkInit"),
            isNativeJniLinked = true,
        )
        assertEquals(DiscordSocialSdkStatus.READY_WITH_OFFICIAL_APP_ID, readyWithApp.status)
        assertTrue(readyWithApp.missingComponents.isEmpty())
        assertTrue(readyWithApp.summaryPtBr.contains("com.discord"))

        assertTrue(DiscordSocialSdkBridge.SOCIAL_SDK_CLASS_CANDIDATES.contains("com.discord.socialsdk.DiscordSocialSdkInit"))
        assertTrue(DiscordSocialSdkBridge.SOCIAL_SDK_CLASS_CANDIDATES.contains("com.discord.socialsdk.AuthenticationActivity"))
    }

    @Test
    fun `discord account store encrypts tokens, switches accounts and disconnects cleanly`() {
        val store = Discord034PrefStore()
        val prefs = DiscordPreferences(store)

        val secretToken = "sample-session-token-987654321"
        val acc1 = DiscordAccountStore.upsertAccount(
            preferences = prefs,
            id = "111222333",
            username = "reader_one",
            globalName = "Reader One",
            avatarId = "abc123",
            plainToken = secretToken,
        )
        assertTrue(acc1.isActive)
        assertEquals("https://cdn.discordapp.com/avatars/111222333/abc123.png?size=512", acc1.avatarUrl)

        val storedJson = prefs.discordAccountsJson().get()
        assertFalse(storedJson.contains(secretToken), "Plaintext token must never be persisted in JSON")
        assertEquals(secretToken, DiscordAccountStore.getActiveToken(prefs))

        val acc2 = DiscordAccountStore.upsertAccount(
            preferences = prefs,
            id = "444555666",
            username = "reader_two",
            globalName = "Reader Two",
            avatarId = null,
            plainToken = "second-session-token",
            makeActive = true,
        )
        assertEquals("444555666", DiscordAccountStore.getActiveAccount(prefs)?.id)
        assertEquals("second-session-token", DiscordAccountStore.getActiveToken(prefs))
        assertNull(acc2.avatarUrl)

        DiscordAccountStore.setActiveAccount(prefs, acc1.id)
        assertEquals(acc1.id, DiscordAccountStore.getActiveAccount(prefs)?.id)
        assertEquals(secretToken, DiscordAccountStore.getActiveToken(prefs))

        DiscordAccountStore.disconnectAll(prefs)
        assertTrue(DiscordAccountStore.getAccounts(prefs).isEmpty())
        assertEquals("", DiscordAccountStore.getActiveToken(prefs))
        assertFalse(prefs.enabled().get())
    }

    @Test
    fun `komikku style gateway websocket completes hello identify ready presence update and disconnect`() = runBlocking {
        val receivedFrames = CopyOnWriteArrayList<String>()
        val wsServer = LoopbackWebSocketServer(
            onOpen = { sendText, _ -> sendText("""{"op":10,"d":{"heartbeat_interval":30000}}""") },
            onMessage = { frame, sendText ->
                receivedFrames.add(frame)
                if (frame.contains("\"op\":2")) {
                    sendText("""{"t":"READY","s":1,"op":0,"d":{"v":10}}""")
                }
            },
        )
        wsServer.start()
        try {
            val client = DiscordRpcClient(
                tokenProvider = { "mock-gateway-token" },
                status = "online",
                gatewayUrl = "ws://127.0.0.1:${wsServer.port}/?encoding=json&v=10",
                httpClient = OkHttpClient(),
            )
            withTimeout(5_000) {
                client.isConnected.first { it }
            }
            val sent = client.updateRPC(
                Activity(
                    name = "Project Nox",
                    details = "Frieren",
                    state = "Cap. 128 • Pág. 14/22",
                    type = ActivityType.WATCHING.value,
                ),
                since = 1_700_000_000_000L,
            )
            assertTrue(sent)
            Thread.sleep(150)
            client.closeRPC()
            Thread.sleep(150)

            assertTrue(receivedFrames.any { it.contains("\"op\":2") && it.contains("\"token\":\"mock-gateway-token\"") })
            assertTrue(receivedFrames.any { it.contains("\"op\":3") && it.contains("Frieren") })
            assertTrue(receivedFrames.any { it.contains("\"status\":\"offline\"") })
        } finally {
            wsServer.close()
        }
    }

    @Test
    fun `gateway websocket halts reconnects immediately on fatal 4004 auth close code`() = runBlocking {
        val fatalCode = java.util.concurrent.atomic.AtomicInteger(-1)
        val wsServer = LoopbackWebSocketServer(
            onOpen = { _, sendClose -> sendClose(4004, "Authentication failed") },
            onMessage = { _, _ -> },
        )
        wsServer.start()
        try {
            val client = DiscordRpcClient(
                tokenProvider = { "expired-token" },
                status = "online",
                gatewayUrl = "ws://127.0.0.1:${wsServer.port}/?encoding=json&v=10",
                httpClient = OkHttpClient(),
                onFatalAuthFailure = { code, _ -> fatalCode.set(code) },
            )
            val err = withTimeout(5_000) {
                client.fatalError.first { it != null }
            }
            assertNotNull(err)
            assertEquals(4004, fatalCode.get())
            assertFalse(client.isConnected.value)
        } finally {
            wsServer.close()
        }
    }

    @Test
    fun `expanded global navigation screens and external asset privacy filter behave cleanly`() = runBlocking {
        DiscordExternalAssetResolver.clearCacheForTests()
        val store = Discord034PrefStore()
        val prefs = DiscordPreferences(store).apply { enabled().set(true) }
        val mgr = DiscordRichPresenceManager(prefs, clockMs = { 10_000L })

        val mangaExt = mgr.updateAppNavigationPresence(DiscordAppScreen.BROWSE_MANGA_EXTENSIONS)
        assertEquals("Extensões de mangás", mangaExt.state)
        assertEquals("Navegando", mangaExt.details)
        val animeExt = mgr.updateAppNavigationPresence(DiscordAppScreen.BROWSE_ANIME_EXTENSIONS)
        assertEquals("Extensões de animes", animeExt.state)
        val novelExt = mgr.updateAppNavigationPresence(DiscordAppScreen.BROWSE_NOVEL_EXTENSIONS)
        assertEquals("Extensões de novels", novelExt.state)
        val dl = mgr.updateAppNavigationPresence(DiscordAppScreen.DOWNLOADS)
        assertEquals("Downloads", dl.state)
        assertEquals("Navegando", dl.details)

        val resolver = DiscordExternalAssetResolver(
            applicationId = "123456789012345678",
            tokenProvider = { "unused" },
            client = OkHttpClient(),
        )
        assertNull(resolver.resolveAssetUri("https://api.telegram.org/file/bot123:secret/cover.jpg"))
        assertNull(resolver.resolveAssetUri(null))
        assertEquals("mp:external/already-proxied", resolver.resolveAssetUri("mp:external/already-proxied"))

        val noAppIdResolver = DiscordExternalAssetResolver(
            applicationId = "",
            tokenProvider = { "tok" },
            client = OkHttpClient(),
        )
        assertNull(noAppIdResolver.resolveAssetUri("https://example.org/cover.jpg"))
        assertEquals(
            DiscordOAuthClient.PUBLIC_RPC_FALLBACK_APPLICATION_ID,
            DiscordOAuthClient.resolveRpcApplicationId("", ""),
        )
    }

    @Test
    fun `discord gateway payloads use komikku semantics, nox logo, small overlay badge, and restore nav`() = runBlocking {
        DiscordExternalAssetResolver.clearCacheForTests()
        val store = Discord034PrefStore()
        val prefs = DiscordPreferences(store).apply {
            enabled().set(true)
            showCover().set(true)
            showTitle().set(true)
            showProgress().set(true)
        }
        val mgr = DiscordRichPresenceManager(prefs, clockMs = { 20_000L })

        val navSnap = mgr.updateAppNavigationPresence(DiscordAppScreen.LIBRARY)
        val navActivity = DiscordRichPresenceManager.buildGatewayActivity(navSnap)
        assertEquals(ActivityType.PLAYING.value, navActivity.type)
        assertEquals("Project Nox", navActivity.name)
        assertEquals("Navegando", navActivity.details)
        assertEquals("Biblioteca", navActivity.state)
        assertEquals(DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL, navActivity.assets?.largeImage)
        assertNull(navActivity.assets?.smallImage)

        val mangaSnap = mgr.updateMangaPresence(
            title = "Solo Leveling",
            chapterName = "Chapter 202",
            currentPage = 1,
            totalPages = 43,
            coverUrl = "https://cdn.example.org/sl-cover.jpg",
        )
        val mangaActivity = DiscordRichPresenceManager.buildGatewayActivity(mangaSnap)
        assertEquals(ActivityType.PLAYING.value, mangaActivity.type)
        assertEquals("Project Nox", mangaActivity.name)
        assertEquals("Solo Leveling", mangaActivity.details)
        assertEquals("Capítulo 202 · Pág. 1/43", mangaActivity.state)
        assertEquals(DiscordCoverFraming.framePublicCoverUrlToSquare("https://cdn.example.org/sl-cover.jpg"), mangaActivity.assets?.largeImage)
        assertEquals(DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL, mangaActivity.assets?.smallImage)
        assertEquals("Project Nox", mangaActivity.assets?.smallText)

        val novelSnap = mgr.updateNovelPresence(
            title = "Lord of the Mysteries",
            chapterName = "Capítulo 120",
            progressPercent = 45.0f,
            coverUrl = "https://cdn.example.org/lotm.jpg",
        )
        val novelActivity = DiscordRichPresenceManager.buildGatewayActivity(novelSnap)
        assertEquals(ActivityType.PLAYING.value, novelActivity.type)
        assertEquals("Project Nox", novelActivity.name)
        assertEquals("Lord of the Mysteries", novelActivity.details)
        assertEquals("Capítulo 120 · 45%", novelActivity.state)
        assertEquals(DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL, novelActivity.assets?.smallImage)

        val animeSnap = mgr.updateAnimePresence(
            title = "Solo Leveling",
            episodeLabel = "Episódio 08",
            positionMs = 755_000L,
            durationMs = 1_440_000L,
            isPaused = false,
            coverUrl = "https://cdn.example.org/sl-anime.jpg",
        )
        val animeActivity = DiscordRichPresenceManager.buildGatewayActivity(animeSnap)
        assertEquals(ActivityType.WATCHING.value, animeActivity.type)
        assertEquals("Project Nox", animeActivity.name)
        assertEquals("Solo Leveling", animeActivity.details)
        assertEquals("Episódio 08", animeActivity.state)
        assertEquals(DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL, animeActivity.assets?.smallImage)

        val animePausedSnap = mgr.updateAnimePresence(
            title = "Solo Leveling",
            episodeLabel = "Episódio 08",
            positionMs = 755_000L,
            durationMs = 1_440_000L,
            isPaused = true,
            coverUrl = "https://cdn.example.org/sl-anime.jpg",
        )
        val animePausedActivity = DiscordRichPresenceManager.buildGatewayActivity(animePausedSnap)
        assertEquals("Pausado · Episódio 08 · 12:35/24:00", animePausedActivity.state)

        val restored = mgr.restoreLastNavigationPresence()
        assertEquals(DiscordMediaType.NAVIGATION, restored.mediaType)
        assertEquals("Biblioteca", restored.state)
    }

    @Test
    fun `external asset resolver batches and caches urls cleanly`() = runBlocking {
        DiscordExternalAssetResolver.clearCacheForTests()
        var hits = 0
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/external-assets") { ex ->
            hits++
            val responseJson = """
                [
                  {"url":"https://cdn.example.org/cover.jpg","external_asset_path":"external/hash1/https/cdn.example.org/cover.jpg"},
                  {"url":"https://raw.githubusercontent.com/ProjectNox-org/project-nox-app/main/app/src/main/res/drawable-nodpi/ic_nox_large.png","external_asset_path":"external/hash2/https/nox_logo.png"}
                ]
            """.trimIndent()
            val bytes = responseJson.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val resolver = DiscordExternalAssetResolver(
                applicationId = "962990036020756480",
                tokenProvider = { "tok" },
                client = OkHttpClient(),
                endpointOverride = "http://127.0.0.1:${server.address.port}/external-assets",
            )
            val first = resolver.resolveAssetUris(
                listOf("https://cdn.example.org/cover.jpg", DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL),
            )
            assertEquals("mp:external/hash1/https/cdn.example.org/cover.jpg", first["https://cdn.example.org/cover.jpg"])
            assertEquals("mp:external/hash2/https/nox_logo.png", first[DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL])
            assertEquals(1, hits)

            // Second lookup hits in-memory cache (zero extra HTTP requests)
            val second = resolver.resolveAssetUris(
                listOf("https://cdn.example.org/cover.jpg", DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL),
            )
            assertEquals(first, second)
            assertEquals(1, hits)
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `streaming presence, buttons, useChapterTitles, showSource and single-url batch fallback work`() = runBlocking {
        DiscordExternalAssetResolver.clearCacheForTests()
        val store = Discord034PrefStore()
        val prefs = DiscordPreferences(store).apply {
            enabled().set(true)
            showStreaming().set(true)
            showButtons().set(true)
            showSource().set(true)
            useChapterTitles().set(true)
        }
        val mgr = DiscordRichPresenceManager(prefs, clockMs = { 50_000L })

        val streamSnap = mgr.updateStreamingPresence(
            title = "Interstellar",
            episodeLabel = "1080p Dublado",
            positionMs = 120_000L,
            durationMs = 600_000L,
            isPaused = false,
            coverUrl = "https://cdn.example.org/interstellar.jpg",
            sourceName = "FenixFlix",
        )
        assertTrue(streamSnap.active)
        assertEquals(DiscordMediaType.STREAMING, streamSnap.mediaType)
        assertTrue(streamSnap.state.contains("FenixFlix"))
        val streamAct = DiscordRichPresenceManager.buildGatewayActivity(streamSnap, showButtons = true)
        assertEquals(ActivityType.WATCHING.value, streamAct.type)
        assertEquals(listOf(DiscordRichPresenceManager.NOX_DOWNLOAD_BUTTON_LABEL), streamAct.buttons)
        assertEquals(listOf(DiscordRichPresenceManager.NOX_DOWNLOAD_BUTTON_URL), streamAct.metadata?.buttonUrls)

        val mangaSnap = mgr.updateMangaPresence(
            title = "Bleach",
            chapterName = "Chapter 1 - Strawberry",
            currentPage = 3,
            totalPages = 55,
            coverUrl = "https://cdn.example.org/bleach.jpg",
            metadata = DiscordContentMetadata(title = "Bleach", sourceName = "MangaDex"),
        )
        assertTrue(mangaSnap.state.contains("Chapter 1 - Strawberry"))
        assertTrue(mangaSnap.state.contains("MangaDex"))

        // Batch returns 400 when bad cover is included, single-URL retry MUST still resolve valid Nox logo!
        val server = com.sun.net.httpserver.HttpServer.create(java.net.InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/external-assets") { ex ->
            val body = String(ex.requestBody.readBytes())
            if (body.contains("bad-cover")) {
                ex.sendResponseHeaders(400, 0)
                ex.responseBody.close()
            } else {
                val resp = """[{"url":"https://raw.githubusercontent.com/ProjectNox-org/project-nox-app/main/app/src/main/res/drawable-nodpi/ic_nox_large.png","external_asset_path":"external/logo/nox.png"}]"""
                val bytes = resp.toByteArray()
                ex.sendResponseHeaders(200, bytes.size.toLong())
                ex.responseBody.use { it.write(bytes) }
            }
        }
        server.start()
        try {
            val resolver = DiscordExternalAssetResolver(
                applicationId = "962990036020756480",
                tokenProvider = { "tok" },
                client = OkHttpClient(),
                endpointOverride = "http://127.0.0.1:${server.address.port}/external-assets",
            )
            val resolved = resolver.resolveAssetUris(
                listOf("https://bad.example.org/bad-cover.jpg", DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL),
            )
            assertNull(resolved["https://bad.example.org/bad-cover.jpg"])
            assertEquals("mp:external/logo/nox.png", resolved[DiscordCoverFraming.NOX_OFFICIAL_LOGO_URL])
        } finally {
            server.stop(0)
        }
    }

    @Test
    fun `gateway websocket replays last presence on READY after reconnect`() = runBlocking {
        val frames = CopyOnWriteArrayList<String>()
        val connCount = java.util.concurrent.atomic.AtomicInteger(0)
        val wsServer = LoopbackWebSocketServer(
            onOpen = { sendText, _ ->
                connCount.incrementAndGet()
                sendText("""{"op":10,"d":{"heartbeat_interval":30000}}""")
            },
            onMessage = { frame, sendText ->
                frames.add(frame)
                if (frame.contains("\"op\":2")) {
                    sendText("""{"t":"READY","s":1,"op":0,"d":{"v":10}}""")
                } else if (frame.contains("\"op\":3") && frame.contains("ReplayMe") && connCount.get() == 1) {
                    // Ask client to reconnect cleanly (op=7)
                    sendText("""{"op":7,"d":null}""")
                }
            },
        )
        wsServer.start()
        try {
            val client = DiscordRpcClient(
                tokenProvider = { "tok-replay" },
                status = "online",
                gatewayUrl = "ws://127.0.0.1:${wsServer.port}/?encoding=json&v=10",
                httpClient = OkHttpClient(),
            )
            withTimeout(5_000) { client.isConnected.first { it } }
            assertTrue(client.updateRPC(Activity(name = "Project Nox", details = "ReplayMe", state = "Cap. 1")))
            // Wait for reconnect + second READY (base backoff is 5s)
            withTimeout(12_000) {
                while (frames.count { it.contains("\"op\":3") && it.contains("ReplayMe") } < 2) {
                    kotlinx.coroutines.delay(150)
                }
            }
            assertTrue(connCount.get() >= 2)
            assertTrue(frames.count { it.contains("\"op\":3") && it.contains("ReplayMe") } >= 2)
            client.closeRPC()
        } finally {
            wsServer.close()
        }
    }
}

private class LoopbackWebSocketServer(
    private val onOpen: ((String) -> Unit, (Int, String) -> Unit) -> Unit,
    private val onMessage: (String, (String) -> Unit) -> Unit,
) {
    private val running = AtomicBoolean(true)
    private val serverSocket = ServerSocket(0, 8, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = serverSocket.localPort

    fun start() {
        Thread({
            while (running.get()) {
                val sock = try {
                    serverSocket.accept()
                } catch (_: Throwable) {
                    break
                }
                Thread({
                    sock.use { client ->
                        runCatching {
                            val input = client.getInputStream()
                            val out = client.getOutputStream()
                            val headers = readHttpHeaders(input)
                            val key = Regex("Sec-WebSocket-Key:\\s*([^\r\n]+)", RegexOption.IGNORE_CASE)
                                .find(headers)?.groupValues?.get(1)?.trim() ?: return@use
                            val acceptBytes = MessageDigest.getInstance("SHA-1")
                                .digest("${key}258EAFA5-E914-47DA-95CA-C5AB0DC85B11".toByteArray())
                            val accept = Base64.getEncoder().encodeToString(acceptBytes)
                            val handshake = (
                                "HTTP/1.1 101 Switching Protocols\r\n" +
                                    "Upgrade: websocket\r\n" +
                                    "Connection: Upgrade\r\n" +
                                    "Sec-WebSocket-Accept: $accept\r\n\r\n"
                                ).toByteArray()
                            out.write(handshake)
                            out.flush()

                            val sendLock = Any()
                            val sendText: (String) -> Unit = { txt ->
                                synchronized(sendLock) { writeFrame(out, 0x1, txt.toByteArray()) }
                            }
                            val sendClose: (Int, String) -> Unit = { code, reason ->
                                synchronized(sendLock) {
                                    val rBytes = reason.toByteArray()
                                    val buf = ByteBuffer.allocate(2 + rBytes.size)
                                    buf.putShort(code.toShort())
                                    buf.put(rBytes)
                                    writeFrame(out, 0x8, buf.array())
                                }
                            }
                            onOpen(sendText, sendClose)
                            while (running.get()) {
                                val frame = readTextFrame(input) ?: break
                                onMessage(frame, sendText)
                            }
                        }
                    }
                }, "nox-ws-worker").apply { isDaemon = true }.start()
            }
        }, "nox-ws-accept").apply { isDaemon = true }.start()
    }

    fun close() {
        running.set(false)
        runCatching { serverSocket.close() }
    }

    private fun readHttpHeaders(input: InputStream): String {
        val baos = ByteArrayOutputStream()
        var last4 = 0
        while (true) {
            val b = input.read()
            if (b < 0) break
            baos.write(b)
            last4 = ((last4 shl 8) or (b and 0xFF))
            if (last4 == 0x0D0A0D0A) break
        }
        return baos.toString("UTF-8")
    }

    private fun writeFrame(out: OutputStream, opcode: Int, payload: ByteArray) {
        out.write(0x80 or (opcode and 0x0F))
        when {
            payload.size <= 125 -> out.write(payload.size)
            payload.size <= 65535 -> {
                out.write(126)
                out.write((payload.size shr 8) and 0xFF)
                out.write(payload.size and 0xFF)
            }
            else -> {
                out.write(127)
                val len = payload.size.toLong()
                for (i in 7 downTo 0) out.write(((len shr (i * 8)) and 0xFF).toInt())
            }
        }
        out.write(payload)
        out.flush()
    }

    private fun readTextFrame(input: InputStream): String? {
        val b1 = input.read()
        val b2 = input.read()
        if (b1 < 0 || b2 < 0) return null
        val opcode = b1 and 0x0F
        if (opcode == 0x8) return null
        val masked = (b2 and 0x80) != 0
        var len = b2 and 0x7F
        if (len == 126) {
            len = ((input.read() shl 8) or input.read())
        } else if (len == 127) {
            var l = 0L
            for (i in 0 until 8) l = (l shl 8) or input.read().toLong()
            len = l.toInt()
        }
        val mask = ByteArray(4)
        if (masked) {
            var r = 0
            while (r < 4) r += input.read(mask, r, 4 - r).coerceAtLeast(1)
        }
        val payload = ByteArray(len)
        var off = 0
        while (off < len) {
            val read = input.read(payload, off, len - off)
            if (read < 0) return null
            off += read
        }
        if (masked) {
            for (i in 0 until len) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
        }
        return if (opcode == 0x1) String(payload, Charsets.UTF_8) else readTextFrame(input)
    }
}

private class Discord034PrefStore : PreferenceStore {
    private val map = HashMap<String, Any?>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> pref(key: String, defaultValue: T): Preference<T> = object : Preference<T> {
        private val flow = MutableStateFlow((map[key] as? T) ?: defaultValue)
        override fun key(): String = key
        override fun get(): T = (map[key] as? T) ?: defaultValue
        override fun set(value: T) {
            map[key] = value
            flow.value = value
        }
        override fun isSet(): Boolean = map.containsKey(key)
        override fun delete() {
            map.remove(key)
            flow.value = defaultValue
        }
        override fun defaultValue(): T = defaultValue
        override fun changes(): Flow<T> = flow
        override fun stateIn(scope: CoroutineScope): StateFlow<T> = flow.stateIn(scope, SharingStarted.Eagerly, get())
    }

    override fun getString(key: String, defaultValue: String) = pref(key, defaultValue)
    override fun getLong(key: String, defaultValue: Long) = pref(key, defaultValue)
    override fun getInt(key: String, defaultValue: Int) = pref(key, defaultValue)
    override fun getFloat(key: String, defaultValue: Float) = pref(key, defaultValue)
    override fun getBoolean(key: String, defaultValue: Boolean) = pref(key, defaultValue)
    override fun getStringSet(key: String, defaultValue: Set<String>) = pref(key, defaultValue)
    override fun <T> getObjectFromString(key: String, defaultValue: T, serializer: (T) -> String, deserializer: (String) -> T) = pref(key, defaultValue)
    override fun <T> getObjectFromInt(key: String, defaultValue: T, serializer: (T) -> Int, deserializer: (Int) -> T) = pref(key, defaultValue)
    override fun <T> getObjectSetFromStringSet(key: String, defaultValue: Set<T>, serializer: (T) -> String, deserializer: (String) -> T?) = pref(key, defaultValue)
    override fun getAll(): Map<String, *> = map
}
