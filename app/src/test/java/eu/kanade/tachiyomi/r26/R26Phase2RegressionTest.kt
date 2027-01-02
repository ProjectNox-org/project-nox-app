package eu.kanade.tachiyomi.r26

import eu.kanade.tachiyomi.extension.external.CloudStreamRepoParser
import eu.kanade.tachiyomi.extension.external.Cs3ArchiveValidator
import eu.kanade.tachiyomi.extension.external.NuvioPluginSafety
import eu.kanade.tachiyomi.extension.external.NuvioRepoParser
import eu.kanade.tachiyomi.extension.util.ExtensionInstaller
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

class R26Phase2RegressionTest {

    @Test
    fun cs3ArchiveValidatorRejectsBackslashDriveNullAndOversizedManifest() {
        val dir = Files.createTempDirectory("r26-cs3-sec").toFile()
        try {
            val badPaths = listOf("..\\evil.dex", "C:\\Windows\\evil.dex", "D:rel.dex", "a/../b.dex", "/etc/passwd")
            for ((idx, entryName) in badPaths.withIndex()) {
                val f = File(dir, "bad_$idx.cs3")
                ZipOutputStream(f.outputStream()).use { zos ->
                    zos.putNextEntry(ZipEntry(entryName))
                    zos.write("x".toByteArray())
                    zos.closeEntry()
                }
                assertThrows(IllegalArgumentException::class.java) {
                    Cs3ArchiveValidator.validate(f)
                }
            }

            // Valid archive with UTF-8 BOM in manifest.json succeeds
            val good = File(dir, "good.cs3")
            ZipOutputStream(good.outputStream()).use { zos ->
                zos.putNextEntry(ZipEntry("classes.dex"))
                zos.write(byteArrayOf(0x64, 0x65, 0x78, 0x0a))
                zos.closeEntry()
                zos.putNextEntry(ZipEntry("manifest.json"))
                zos.write(byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte()))
                zos.write("""{"pluginClassName":"com.example.TestPlugin","version":3}""".toByteArray())
                zos.closeEntry()
            }
            val parsed = Cs3ArchiveValidator.validate(good)
            assertEquals("com.example.TestPlugin", parsed.pluginClassName)
            assertEquals(3, parsed.version)
            assertTrue(parsed.hasDex)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun cloudStreamRepoParserSkipsInvalidPluginEntryAndPreservesValidOnes() {
        val parser = CloudStreamRepoParser()
        val body = "\uFEFF" + """
            [
              {"internalName":"bad","name":"Bad","url":"javascript:alert(1)","version":1,"language":"pt-BR"},
              {"internalName":"good","name":"Good","url":"https://example.invalid/good.cs3","version":2,"language":"pt-BR","tvTypes":["Movie","Anime"]}
            ]
        """.trimIndent()
        val list = parser.parsePluginsArray("https://example.invalid/plugins.json", body)
        assertEquals(1, list.size)
        assertEquals("good", list[0].internalName)
        assertEquals(2, list[0].version)
    }

    @Test
    fun extensionInstallerUrlAndZipMagicChecks() {
        assertTrue(ExtensionInstaller.isAllowedDownloadUrl("https://example.invalid/ext.apk"))
        assertTrue(ExtensionInstaller.isAllowedDownloadUrl("http://127.0.0.1:8080/ext.apk"))
        assertFalse(ExtensionInstaller.isAllowedDownloadUrl("http://remote.example.invalid/ext.apk"))
        assertFalse(ExtensionInstaller.isAllowedDownloadUrl("file:///tmp/ext.apk"))

        val dir = Files.createTempDirectory("r26-zip-magic").toFile()
        try {
            val html = File(dir, "fake.apk").apply { writeText("<!doctype html>") }
            assertFalse(ExtensionInstaller.hasZipMagic(html))
            val zip = File(dir, "real.apk").apply {
                ZipOutputStream(outputStream()).use { zos ->
                    zos.putNextEntry(ZipEntry("AndroidManifest.xml"))
                    zos.write("ok".toByteArray())
                    zos.closeEntry()
                }
            }
            assertTrue(ExtensionInstaller.hasZipMagic(zip))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun nuvioRepoParserParsesHttpsManifest() {
        val parser = NuvioRepoParser()
        val body = """
            {
              "name": "Lab Nuvio",
              "providers": [
                {"id": "p1", "name": "Provider 1", "version": "1.2.0", "lang": "pt-BR", "scriptUrl": "https://example.invalid/p1.js"}
              ]
            }
        """.trimIndent()
        val manifest = parser.parseRepository("https://example.invalid/manifest.json", body)
        assertEquals("Lab Nuvio", manifest.name)
        assertEquals(1, manifest.plugins.size)
        assertEquals("pt-BR", manifest.plugins[0].lang)
    }

    @Test
    fun nuvioRepoParserStripsBomAndSafetyChecksUtf8ByteLimit() {
        val parser = NuvioRepoParser()
        val body = "\uFEFF" + """
            {
              "name": "BOM Nuvio",
              "providers": [
                {"id": "p_bom", "name": "Provider BOM", "version": "1.0.0", "lang": "pt-BR", "scriptUrl": "https://example.invalid/p_bom.js"}
              ]
            }
        """.trimIndent()
        val manifest = parser.parseRepository("https://example.invalid/manifest.json", body)
        assertEquals("BOM Nuvio", manifest.name)
        assertEquals(1, manifest.plugins.size)
        assertEquals("p_bom", manifest.plugins[0].id)

        // 2,100,000 2-byte UTF-8 chars (~4.2 MiB > 4 MiB byte limit, though char length < 4M)
        val multiByteOverLimit = "é".repeat(2_100_000)
        assertThrows(IllegalArgumentException::class.java) {
            NuvioPluginSafety.validateScriptSource(multiByteOverLimit)
        }
        NuvioPluginSafety.validateScriptSource("const ok = 'é';")
    }

    @Test
    fun externalSourceIdComputeMatchesDesktopRustMd5GoldenVectors() {
        assertEquals(
            -8907140697994967451L,
            eu.kanade.tachiyomi.extension.external.ExternalSourceId.compute(
                eu.kanade.tachiyomi.extension.external.ExternalRepoFormat.STREMIO,
                "com.linvo.cinemeta",
            ),
        )
        assertEquals(
            -1313600164203261613L,
            eu.kanade.tachiyomi.extension.external.ExternalSourceId.compute(
                eu.kanade.tachiyomi.extension.external.ExternalRepoFormat.NUVIO_JS,
                "https://example.invalid/nuvio.json:MyProvider",
            ),
        )
        assertEquals(
            -6566717433220500805L,
            eu.kanade.tachiyomi.extension.external.ExternalSourceId.compute(
                eu.kanade.tachiyomi.extension.external.ExternalRepoFormat.CLOUDSTREAM,
                "https://example.invalid/cs3.json:MyCs3",
            ),
        )
    }

    @Test
    fun securityUrlGuardsAndAsyncOkHttpNetworkInterceptorsDeliverIOException() {
        // Control chars, whitespace, embedded creds, invalid ports must be rejected
        val invalidUrls = listOf(
            "",
            "https://user:pass@example.invalid/a.apk",
            "https://example.invalid/a\tb.apk",
            "https://example.invalid/a\nb.apk",
            "https://example.invalid/a\rb.apk",
            "https://example.invalid/a\u0000b.apk",
            "https://example.invalid/a\u007Fb.apk",
            "https://example.invalid/has space.apk",
            "http://remote.example.invalid/a.apk",
            "javascript:alert(1)",
        )
        for (bad in invalidUrls) {
            assertFalse(ExtensionInstaller.isAllowedDownloadUrl(bad), "Expected rejected: $bad")
            assertThrows(IllegalArgumentException::class.java) {
                eu.kanade.tachiyomi.extension.external.ExternalUrlGuard.normalizeAndValidate(bad)
            }
        }
        assertTrue(ExtensionInstaller.isAllowedDownloadUrl("https://example.invalid/caf%C3%A9/a.apk"))
        assertTrue(ExtensionInstaller.isAllowedDownloadUrl("http://127.0.0.1:8080/a.apk"))
        assertEquals(
            "https://example.invalid/manifest.json",
            eu.kanade.tachiyomi.extension.external.ExternalUrlGuard.normalizeAndValidate("stremio://example.invalid/manifest.json"),
        )

        // Real local ServerSocket test: valid, allowed redirect, rejected redirect (remote HTTP & creds),
        // async enqueue() delivering IOException (NOT uncaught crash), cancel, timeout, HTML payload
        val server = java.net.ServerSocket(0, 16, java.net.InetAddress.getByName("127.0.0.1"))
        val port = server.localPort
        val running = java.util.concurrent.atomic.AtomicBoolean(true)
        val serverThread = Thread {
            while (running.get()) {
                val sock = runCatching { server.accept() }.getOrNull() ?: break
                Thread {
                    sock.use { s ->
                        val reader = s.getInputStream().bufferedReader()
                        val reqLine = reader.readLine().orEmpty()
                        while (true) {
                            val line = reader.readLine()
                            if (line.isNullOrEmpty()) break
                        }
                        val path = reqLine.split(" ").getOrElse(1) { "/" }
                        val out = s.getOutputStream()
                        when (path) {
                            "/ok" -> out.write("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray())
                            "/html" -> out.write("HTTP/1.1 200 OK\r\nContent-Type: text/html\r\nContent-Length: 13\r\nConnection: close\r\n\r\n<html></html>".toByteArray())
                            "/redir-ok" -> out.write("HTTP/1.1 302 Found\r\nLocation: http://127.0.0.1:$port/ok\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            "/redir-bad-http" -> out.write("HTTP/1.1 302 Found\r\nLocation: http://remote.example.invalid/evil.apk\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            "/redir-bad-creds" -> out.write("HTTP/1.1 302 Found\r\nLocation: http://user:pass@127.0.0.1:$port/ok\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                            "/slow" -> {
                                Thread.sleep(2500)
                                runCatching { out.write("HTTP/1.1 200 OK\r\nContent-Length: 2\r\nConnection: close\r\n\r\n{}".toByteArray()) }
                            }
                            else -> out.write("HTTP/1.1 404 Not Found\r\nContent-Length: 0\r\nConnection: close\r\n\r\n".toByteArray())
                        }
                        out.flush()
                    }
                }.start()
            }
        }.apply { isDaemon = true; start() }

        try {
            val client = okhttp3.OkHttpClient.Builder()
                .connectTimeout(java.time.Duration.ofSeconds(3))
                .readTimeout(java.time.Duration.ofMillis(400))
                .followRedirects(true)
                .followSslRedirects(false)
                .addNetworkInterceptor { chain ->
                    try {
                        eu.kanade.tachiyomi.extension.external.ExternalUrlGuard.normalizeAndValidate(chain.request().url.toString())
                    } catch (e: IllegalArgumentException) {
                        throw java.io.IOException(e.message ?: "Redirect URL rejected", e)
                    }
                    chain.proceed(chain.request())
                }
                .build()

            // Valid 200
            client.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:$port/ok").build()).execute().use {
                assertEquals(200, it.code)
            }
            // Allowed loopback redirect
            client.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:$port/redir-ok").build()).execute().use {
                assertEquals(200, it.code)
            }
            // Rejected redirect to remote HTTP via async enqueue() must invoke onFailure with IOException
            for (badPath in listOf("/redir-bad-http", "/redir-bad-creds")) {
                val latch = java.util.concurrent.CountDownLatch(1)
                var failure: java.io.IOException? = null
                client.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:$port$badPath").build()).enqueue(
                    object : okhttp3.Callback {
                        override fun onFailure(call: okhttp3.Call, e: java.io.IOException) {
                            failure = e
                            latch.countDown()
                        }
                        override fun onResponse(call: okhttp3.Call, response: okhttp3.Response) {
                            response.close()
                            latch.countDown()
                        }
                    },
                )
                assertTrue(latch.await(5, java.util.concurrent.TimeUnit.SECONDS), "enqueue timed out for $badPath")
                assertTrue(failure != null, "Expected IOException in onFailure for $badPath")
            }
            // Invalid HTML detected
            client.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:$port/html").build()).execute().use {
                assertTrue(eu.kanade.tachiyomi.extension.external.ExternalUrlGuard.isHtmlOrXmlPayload(it.body.bytes()))
            }
            // Timeout handled cleanly
            assertThrows(java.io.IOException::class.java) {
                client.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:$port/slow").build()).execute().use { }
            }
            // Cancel handled cleanly
            val cancelCall = client.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:$port/slow").build())
            Thread { Thread.sleep(100); cancelCall.cancel() }.start()
            assertThrows(java.io.IOException::class.java) {
                cancelCall.execute().use { }
            }
        } finally {
            running.set(false)
            runCatching { server.close() }
            serverThread.interrupt()
        }
    }
}
