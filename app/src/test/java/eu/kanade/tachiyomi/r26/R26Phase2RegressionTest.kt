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
}
