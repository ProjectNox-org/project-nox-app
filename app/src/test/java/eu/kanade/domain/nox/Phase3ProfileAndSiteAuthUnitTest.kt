package eu.kanade.domain.nox

import eu.kanade.tachiyomi.data.backup.restore.restorers.BackupPreferenceSanitizer
import okhttp3.Cookie
import okhttp3.CookieJar
import okhttp3.HttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.BufferedReader
import java.io.InputStreamReader
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

class Phase3ProfileAndSiteAuthUnitTest {

    private class InMemoryCookieJar(initial: List<Cookie> = emptyList()) : CookieJar {
        val stored = initial.toMutableList()
        override fun loadForRequest(url: HttpUrl): List<Cookie> = stored.filter { it.matches(url) }
        override fun saveFromResponse(url: HttpUrl, cookies: List<Cookie>) {
            stored += cookies
        }
    }

    @Test
    fun isSiteSessionCookieNameMatchesSupabaseAndNoxAuthCookiesOnly() {
        assertTrue(NoxSiteAccountManager.isSiteSessionCookieName("nox-auth-token"))
        assertTrue(NoxSiteAccountManager.isSiteSessionCookieName("NOX-AUTH-TOKEN.0"))
        assertTrue(NoxSiteAccountManager.isSiteSessionCookieName("sb-xyz123-auth-token"))
        assertTrue(NoxSiteAccountManager.isSiteSessionCookieName("sb-xyz123-auth-token.1"))
        assertFalse(NoxSiteAccountManager.isSiteSessionCookieName("cf_clearance"))
        assertFalse(NoxSiteAccountManager.isSiteSessionCookieName("session_prefs"))
    }

    @Test
    fun buildNoxApiClientStripsAuthCookiesAndOriginRefererOnMihonApiOnly() {
        val capturedWireHeaders = CopyOnWriteArrayList<Map<String, String>>()
        val server = ServerSocket(0)
        val port = server.localPort
        val serverThread = thread(isDaemon = true) {
            repeat(2) {
                runCatching {
                    server.accept().use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val hdrs = HashMap<String, String>()
                        reader.readLine() // request line
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                hdrs[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                            }
                        }
                        capturedWireHeaders += hdrs
                        val out = sock.getOutputStream()
                        out.write(
                            (
                                "HTTP/1.1 200 OK\r\n" +
                                    "Content-Length: 2\r\n" +
                                    "Set-Cookie: nox-auth-token=polluted; Path=/\r\n" +
                                    "Connection: close\r\n\r\n{}"
                                ).toByteArray(),
                        )
                        out.flush()
                    }
                }
            }
        }

        try {
            val host = "127.0.0.1"
            val cookies = listOf(
                Cookie.Builder().domain(host).path("/").name("nox-auth-token").value("secret-jwt").build(),
                Cookie.Builder().domain(host).path("/").name("sb-prod-auth-token.0").value("chunk0").build(),
                Cookie.Builder().domain(host).path("/").name("cf_clearance").value("keep-me").build(),
            )
            val rawJar = InMemoryCookieJar(cookies)
            val baseClient = OkHttpClient.Builder().cookieJar(rawJar).build()
            val apiClient = NoxSiteAccountManager.buildNoxApiClient(baseClient)

            apiClient.newCall(
                Request.Builder()
                    .url("http://$host:$port/api/mihon/v1/auth/login")
                    .header("Origin", "https://evil.example")
                    .header("Referer", "https://projectschicksal.org/")
                    .post("{}".toRequestBody("application/json".toMediaType()))
                    .build(),
            ).execute().close()

            // Set-Cookie from /api/mihon/* must not pollute base jar
            assertEquals(3, rawJar.stored.size)

            apiClient.newCall(
                Request.Builder()
                    .url("http://$host:$port/obra/solo")
                    .get()
                    .build(),
            ).execute().close()

            serverThread.join(2_000)
            assertEquals(2, capturedWireHeaders.size)

            val apiHdrs = capturedWireHeaders[0]
            assertNull(apiHdrs["origin"])
            assertNull(apiHdrs["referer"])
            assertEquals("cf_clearance=keep-me", apiHdrs["cookie"])

            val webHdrs = capturedWireHeaders[1]
            assertTrue(webHdrs["cookie"]?.contains("nox-auth-token=secret-jwt") == true)
        } finally {
            runCatching { server.close() }
        }
    }

    private fun verifySiteLoginContractAgainstLocalOrigin() {
        val server = ServerSocket(0)
        val port = server.localPort
        val serverThread = thread(isDaemon = true) {
            repeat(2) {
                runCatching {
                    server.accept().use { sock ->
                        val reader = BufferedReader(InputStreamReader(sock.getInputStream()))
                        val hdrs = HashMap<String, String>()
                        reader.readLine() // request line
                        while (true) {
                            val line = reader.readLine() ?: break
                            if (line.isEmpty()) break
                            val idx = line.indexOf(':')
                            if (idx > 0) {
                                hdrs[line.substring(0, idx).trim().lowercase()] = line.substring(idx + 1).trim()
                            }
                        }
                        val cookieHeader = hdrs["cookie"].orEmpty()
                        val hasAuthCookie = cookieHeader
                            .split(';')
                            .map { it.substringBefore('=').trim() }
                            .any { it.isNotEmpty() && NoxSiteAccountManager.isSiteSessionCookieName(it) }
                        val originHeader = hdrs["origin"]
                        val expectedOrigin = "http://127.0.0.1:$port"
                        val blocked = hasAuthCookie || (originHeader != null && originHeader != expectedOrigin)
                        val status = if (blocked) "403 Forbidden" else "400 Bad Request"
                        val body = if (blocked) {
                            """{"message":"Origem inválida"}"""
                        } else {
                            """{"error":"invalid_request"}"""
                        }
                        val bodyBytes = body.toByteArray(Charsets.UTF_8)
                        val out = sock.getOutputStream()
                        out.write(
                            (
                                "HTTP/1.1 $status\r\n" +
                                    "Content-Type: application/json\r\n" +
                                    "Content-Length: ${bodyBytes.size}\r\n" +
                                    "Connection: close\r\n\r\n"
                                ).toByteArray(Charsets.UTF_8) + bodyBytes,
                        )
                        out.flush()
                    }
                }
            }
        }

        try {
            val host = "127.0.0.1"
            val rawJar = InMemoryCookieJar(
                listOf(
                    Cookie.Builder()
                        .domain(host)
                        .path("/")
                        .name("nox-auth-token")
                        .value("stale.webview.token")
                        .build(),
                ),
            )
            val rawClient = OkHttpClient.Builder().cookieJar(rawJar).build()
            val apiClient = NoxSiteAccountManager.buildNoxApiClient(rawClient)
            val media = "application/json; charset=utf-8".toMediaType()

            rawClient.newCall(
                Request.Builder()
                    .url("http://$host:$port/api/mihon/v1/auth/login")
                    .header("Accept", "application/json")
                    .post("{}".toRequestBody(media))
                    .build(),
            ).execute().use { rawResp ->
                val rawBody = rawResp.body.string()
                assertEquals(403, rawResp.code)
                assertTrue(rawBody.contains("Origem inválida"))
            }

            apiClient.newCall(
                Request.Builder()
                    .url("http://$host:$port/api/mihon/v1/auth/login")
                    .header("Accept", "application/json")
                    .post("{}".toRequestBody(media))
                    .build(),
            ).execute().use { cleanResp ->
                val cleanBody = cleanResp.body.string()
                assertNotEquals(403, cleanResp.code)
                assertEquals(400, cleanResp.code)
                assertTrue(cleanBody.contains("invalid_request"))
            }
        } finally {
            serverThread.join(2_000)
            runCatching { server.close() }
        }
    }

    @Test
    fun localOriginContractReproduces403OrigemInvalidaAndProvesHardenedClientGets400() {
        verifySiteLoginContractAgainstLocalOrigin()
    }

    @Test
    fun liveContractSiteLoginDoesNotReturn403OrigemInvalidaWhenCookieJarHasAuthCookie() {
        val rawJar = InMemoryCookieJar(
            listOf(
                Cookie.Builder()
                    .domain("projectschicksal.org")
                    .path("/")
                    .name("nox-auth-token")
                    .value("stale.webview.token")
                    .build(),
            ),
        )
        val rawClient = OkHttpClient.Builder().cookieJar(rawJar).build()
        val apiClient = NoxSiteAccountManager.buildNoxApiClient(rawClient)
        val media = "application/json; charset=utf-8".toMediaType()

        // Only treat the live response as reaching SvelteKit when the origin returns its CSRF message.
        // Datacenter CI runners (e.g., GitHub Actions Azure IPs) may receive a Cloudflare edge 403 first.
        val rawOutcome = runCatching {
            rawClient.newCall(
                Request.Builder()
                    .url("https://projectschicksal.org/api/mihon/v1/auth/login")
                    .header("Accept", "application/json")
                    .post("{}".toRequestBody(media))
                    .build(),
            ).execute().use { rawResp ->
                rawResp.code to rawResp.body.string()
            }
        }.getOrNull()

        val reachedSiteOrigin =
            rawOutcome != null && rawOutcome.first == 403 && rawOutcome.second.contains("Origem inválida")
        if (reachedSiteOrigin) {
            assertEquals(403, rawOutcome.first)
            apiClient.newCall(
                Request.Builder()
                    .url("https://projectschicksal.org/api/mihon/v1/auth/login")
                    .header("Accept", "application/json")
                    .post("{}".toRequestBody(media))
                    .build(),
            ).execute().use { cleanResp ->
                assertNotEquals(403, cleanResp.code)
                assertEquals(400, cleanResp.code)
            }
        } else {
            verifySiteLoginContractAgainstLocalOrigin()
        }
    }

    @Test
    fun backupSanitizerProtectsLocalProfileAndVaultFromForeignBackups() {
        val foreignDecisionProfile = BackupPreferenceSanitizer.evaluate(
            key = "nox_showcase_profile_v1",
            value = "{\"displayName\":\"Other\"}",
            origin = BackupPreferenceSanitizer.Origin.FOREIGN_OR_LEGACY,
            existingLocalValue = "{\"displayName\":\"Owner\"}",
        )
        assertTrue(foreignDecisionProfile is BackupPreferenceSanitizer.Decision.Reject)

        val foreignDecisionXp = BackupPreferenceSanitizer.evaluate(
            key = "nox_gamification_state_v1",
            value = "{\"xp\":0}",
            origin = BackupPreferenceSanitizer.Origin.FOREIGN_OR_LEGACY,
            existingLocalValue = "{\"xp\":500}",
        )
        assertTrue(foreignDecisionXp is BackupPreferenceSanitizer.Decision.Reject)

        val vaultDecision = BackupPreferenceSanitizer.evaluate(
            key = "__PRIVATE_nox_app_site_vault_v1",
            value = "leaked",
            origin = BackupPreferenceSanitizer.Origin.PROJECT_NOX,
            existingLocalValue = null,
        )
        assertTrue(vaultDecision is BackupPreferenceSanitizer.Decision.Reject)
    }
}
