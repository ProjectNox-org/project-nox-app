package eu.kanade.tachiyomi.r29

import eu.kanade.tachiyomi.ui.browse.external.ExternalAddonsStore
import eu.kanade.tachiyomi.ui.browse.external.ExternalStreamPlayerPolicy
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class R29NuvioCoexistenceTest {

    @Test
    fun `repeated nuvio scraper ids across repos produce distinct deterministic filenames`() {
        for (internalId in listOf("4khdhub", "videasy", "peachify")) {
            val idRepoA = "nuvio:nuvio:111:$internalId"
            val idRepoB = "nuvio:nuvio:222:$internalId"

            val fileA1 = ExternalAddonsStore.nuvioScriptFileName(idRepoA, internalId)
            val fileA2 = ExternalAddonsStore.nuvioScriptFileName(idRepoA, internalId)
            val fileB = ExternalAddonsStore.nuvioScriptFileName(idRepoB, internalId)

            assertEquals(fileA1, fileA2, "Filename must be deterministic for same pluginId")
            assertNotEquals(fileA1, fileB, "Different repos with same internalId '$internalId' must not collide on disk")
            assertTrue(fileA1.startsWith("${internalId}_"), "Filename must keep internal prefix")
            assertTrue(fileA1.endsWith(".js") && fileB.endsWith(".js"), "Filename must end with .js")
        }
    }

    @Test
    fun `special characters in internal id are sanitized without losing uniqueness`() {
        val f1 = ExternalAddonsStore.nuvioScriptFileName("nuvio:repoA:my/bad id!", "my/bad id!")
        val f2 = ExternalAddonsStore.nuvioScriptFileName("nuvio:repoB:my/bad id!", "my/bad id!")
        assertNotEquals(f1, f2)
        assertTrue(Regex("^[a-zA-Z0-9_-]+_[0-9a-f]{8}\\.js$").matches(f1))
        assertTrue(Regex("^[a-zA-Z0-9_-]+_[0-9a-f]{8}\\.js$").matches(f2))
    }

    @Test
    fun `demuxer lavf options scope disguised hls allowances to remote http urls only`() {
        val wl = "http,https,tls,tcp,crypto,data"
        assertEquals(30, wl.length, "mpv %30% length prefix must match whitelist byte length")
        val httpsOpts = ExternalStreamPlayerPolicy.buildDemuxerLavfOptions("  HTTPS://cdn.example/master.m3u8 ")
        val httpOpts = ExternalStreamPlayerPolicy.buildDemuxerLavfOptions("http://cdn.example/index.txt")
        for (opts in listOf(httpsOpts, httpOpts)) {
            assertTrue(opts.contains("protocol_whitelist=%30%http,https,tls,tcp,crypto,data"))
            assertTrue(opts.contains("allowed_extensions=ALL"))
            assertTrue(opts.contains("extension_picky=0"))
            assertTrue(opts.contains("http_persistent=0"))
            assertFalse(opts.contains("file,"))
        }
        for (local in listOf("file:///storage/emulated/0/movie.mp4", "/data/local/tmp/a.m3u8", "")) {
            val opts = ExternalStreamPlayerPolicy.buildDemuxerLavfOptions(local)
            assertFalse(opts.contains("allowed_extensions=ALL"))
            assertFalse(opts.contains("extension_picky=0"))
            assertTrue(opts.contains("reconnect=1"))
        }
    }
}
