package eu.kanade.tachiyomi.r29

import eu.kanade.tachiyomi.extension.external.ExternalRepoFormat
import eu.kanade.tachiyomi.extension.external.ExternalRepoFormatDetector
import eu.kanade.tachiyomi.extension.external.NuvioRepoParser
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class R29StreamingEcosystemsTest {

    @Test
    fun `nuvio repo parser preserves pt-BR and pt from JSON array languages without throwing`() {
        val manifest = """
            {
              "name": "Nuvio Test Repo",
              "scrapers": [
                {
                  "id": "videasy",
                  "name": "VIDEASY",
                  "version": "1.0.0",
                  "contentLanguage": ["en", "de", "es", "pt"],
                  "supportedTypes": ["movie", "tv"],
                  "filename": "videasy.js"
                },
                {
                  "id": "peachify",
                  "name": "Peachify",
                  "version": "1.2.0",
                  "language": ["en", "hi", "pt-BR"],
                  "supportedTypes": ["movie", "tv"],
                  "filename": "peachify.js"
                },
                {
                  "id": "only-en",
                  "name": "OnlyEN",
                  "version": "1.0.0",
                  "languages": ["en"],
                  "supportedTypes": ["movie"],
                  "filename": "en.js"
                },
                {
                  "id": "multi-no-pt",
                  "name": "MultiNoPT",
                  "version": "1.0.0",
                  "language": ["en", "fr"],
                  "supportedTypes": ["movie"],
                  "filename": "multi.js"
                }
              ]
            }
        """.trimIndent()
        val parser = NuvioRepoParser()
        val parsed = parser.parseRepository("https://example.test/manifest.json", manifest)
        assertEquals(4, parsed.plugins.size)
        val byId = parsed.plugins.associateBy { it.id }
        assertEquals("pt", byId["videasy"]?.lang)
        assertEquals("pt-BR", byId["peachify"]?.lang)
        assertEquals("en", byId["only-en"]?.lang)
        assertEquals("all", byId["multi-no-pt"]?.lang)
    }

    @Test
    fun `nuvio resolveNuvioLanguage handles string scalar and empty safely`() {
        val parser = NuvioRepoParser()
        val o1 = Json.parseToJsonElement("""{"lang":"pt-BR"}""").jsonObject
        val o2 = Json.parseToJsonElement("""{"contentLanguage":[]}""").jsonObject
        val o3 = Json.parseToJsonElement("""{}""").jsonObject
        assertEquals("pt-BR", parser.resolveNuvioLanguage(o1))
        assertEquals("en", parser.resolveNuvioLanguage(o2))
        assertEquals("en", parser.resolveNuvioLanguage(o3))
    }

    @Test
    fun `nuvio repo parser handles legacy string language field`() {
        val parser = NuvioRepoParser()
        val o = Json.parseToJsonElement("""{"language":"pt"}""").jsonObject
        assertEquals("pt", parser.resolveNuvioLanguage(o))
        assertFalse(o["language"] is kotlinx.serialization.json.JsonArray)
        assertTrue(parser.resolveNuvioLanguage(JsonObject(emptyMap())) == "en")
    }

    @Test
    fun `cloudstream DataStore uses isolated preferences namespace`() {
        assertEquals("nox_cs3_datastore", com.lagradost.cloudstream3.utils.DataStore.PREFERENCES_NAME)
        assertEquals("folder/key", com.lagradost.cloudstream3.utils.DataStore.getFolderName("folder", "key"))
    }

    @Test
    fun `cloudstream JsUnpacker decodes Dean Edwards packed payload safely without eval`() {
        val packed = "eval(function(p,a,c,k,e,d){return p}('0 1=\"2\";',3,3,'var|url|https://example.test/video.m3u8'.split('|'),0,{}))"
        val unpacker = com.lagradost.cloudstream3.utils.JsUnpacker(packed)
        assertTrue(unpacker.detect())
        val out = unpacker.unpack()
        assertEquals("var url=\"https://example.test/video.m3u8\";", out)
        assertFalse(com.lagradost.cloudstream3.utils.JsUnpacker("plain text").detect())
    }

    @Test
    fun `format detector classifies nuvio manifest_json repos as NUVIO_JS and fenixflix as STREMIO`() {
        val nuvioBody = """{"name":"Lab Nuvio JS Repo","scrapers":[{"id":"peachify","filename":"peachify.js"}]}"""
        assertEquals(
            ExternalRepoFormat.NUVIO_JS,
            ExternalRepoFormatDetector.detect("http://127.0.0.1:49281/nuvio/manifest.json", nuvioBody),
        )
        assertEquals(
            ExternalRepoFormat.NUVIO_JS,
            ExternalRepoFormatDetector.detect("https://raw.githubusercontent.com/user/All-in-One-Nuvio/main/manifest.json", nuvioBody),
        )
        val stremioBody = """{"id":"com.fenixflix","name":"FenixFlix","version":"1.3.3","types":["movie","series"],"resources":["catalog","meta","stream"],"catalogs":[]}"""
        assertEquals(
            ExternalRepoFormat.STREMIO,
            ExternalRepoFormatDetector.detect("https://fenixflix.fenixhub.online/manifest.json", stremioBody),
        )
    }
}
