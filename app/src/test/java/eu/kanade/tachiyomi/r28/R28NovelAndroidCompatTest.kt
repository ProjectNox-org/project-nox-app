package eu.kanade.tachiyomi.r28

import eu.kanade.tachiyomi.extension.novel.NovelSourceWrapper
import eu.kanade.tachiyomi.extension.novel.document.NovelDocumentBridge
import eu.kanade.tachiyomi.extension.novel.document.NovelDocumentKind
import eu.kanade.tachiyomi.extension.novel.isAllowedNovelScriptUrl
import eu.kanade.tachiyomi.extension.novel.runtime.NovelJsDomStore
import eu.kanade.tachiyomi.extension.novel.runtime.NovelJsModuleRegistry
import eu.kanade.tachiyomi.extension.novel.runtime.NovelJsRuntime
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.model.SManga
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToByteArray
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.protobuf.ProtoBuf
import mihon.data.extension.model.NetworkNovelCatalog
import mihon.data.extension.service.ExtensionStoreService
import mihon.data.extension.service.NovelCatalogParser
import mihon.domain.extension.model.ExtensionStore
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertThrows
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.zip.GZIPOutputStream

class R28NovelAndroidCompatTest {

    private val json = Json {
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    private val parser = NovelCatalogParser(json, ProtoBuf)

    private fun gzip(bytes: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(bytes) }
        return out.toByteArray()
    }

    private fun utf8Bom(content: String): ByteArray {
        val bom = byteArrayOf(0xEF.toByte(), 0xBB.toByte(), 0xBF.toByte())
        return bom + content.toByteArray(Charsets.UTF_8)
    }

    private fun encodeNovelCatalog(
        name: String = "Nox Novels",
        shortName: String = "Nox",
        website: String = "https://projectnox.example",
        schemaVersion: String = "1.0.0",
        pluginCount: Int = 1,
        plugins: List<NetworkNovelCatalog.Plugin> = listOf(
            NetworkNovelCatalog.Plugin(
                id = "centralnovel",
                name = "Central Novel",
                version = "1.0.0",
                lang = "Português",
                site = "https://centralnovel.example",
                scriptUrl = "https://cdn.example/CentralNovel[lightnovelwp].js",
                iconUrl = "https://cdn.example/centralnovel.png",
            ),
        ),
    ): ByteArray {
        return ProtoBuf.encodeToByteArray(
            NetworkNovelCatalog(
                name = name,
                shortName = shortName,
                website = website,
                schemaVersion = schemaVersion,
                sourceCommit = "r28test",
                pluginCount = pluginCount,
                plugins = plugins,
            ),
        )
    }

    private fun createStoreService(routes: Map<String, ByteArray>): ExtensionStoreService {
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                val url = chain.request().url.toString()
                val payload = routes[url]
                if (payload == null) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(404)
                        .message("Not Found")
                        .body(ByteArray(0).toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(payload.toResponseBody("application/octet-stream".toMediaType()))
                        .build()
                }
            }
            .build()
        val network = mockk<NetworkHelper> {
            every { this@mockk.client } returns client
        }
        return ExtensionStoreService(network, json, ProtoBuf)
    }

    // ------------------------------------------------------------------
    // NovelCatalogParser
    // ------------------------------------------------------------------

    @Test
    fun `parser strips UTF-8 BOM on json manifests and rejects BOM-prefixed HTML`() {
        val jsonPayload = """
            [
              {
                "id": "alpha",
                "name": "Alpha",
                "version": "1.0.0",
                "lang": "Português",
                "site": "https://alpha.example",
                "url": "https://cdn.example/Alpha[wp].js",
                "unknownExtraField": { "nested": true }
              }
            ]
        """.trimIndent()

        val parsed = parser.parse(Buffer().write(utf8Bom("  \n$jsonPayload")))
        assertFalse(parsed.isProtobuf)
        assertEquals(1, parsed.plugins.size)
        assertEquals("Português", parsed.plugins.single().lang)
        assertEquals("https://cdn.example/Alpha[wp].js", parsed.plugins.single().scriptUrl)

        assertThrows(IllegalArgumentException::class.java) {
            parser.parse(Buffer().write(utf8Bom(" \r\n<!DOCTYPE html><html><body>502</body></html>")))
        }
    }

    @Test
    fun `parser handles protobuf NovelIndex whose name length collides with HTML or JSON characters`() {
        // Length 60 = 0x3C ('<'), 91 = 0x5B ('['), 123 = 0x7B ('{')
        for (collisionLen in listOf(60, 91, 123)) {
            val catalogName = "N".repeat(collisionLen)
            val raw = encodeNovelCatalog(name = catalogName)
            assertEquals(0x0A.toByte(), raw[0], "Expected protobuf field 1 tag 0x0A")
            assertEquals(collisionLen.toByte(), raw[1], "Expected length byte $collisionLen")

            val parsedRaw = parser.parse(Buffer().write(raw))
            assertTrue(parsedRaw.isProtobuf)
            assertEquals(catalogName, parsedRaw.storeMetadata?.name)
            assertEquals(1, parsedRaw.plugins.size)

            val parsedGzip = parser.parse(Buffer().write(gzip(raw)))
            assertTrue(parsedGzip.isProtobuf)
            assertEquals(catalogName, parsedGzip.storeMetadata?.name)

            // Ensure schema v2 with colliding name length still reports schema error, not HTML/JSON error.
            val v2Bytes = encodeNovelCatalog(name = catalogName, schemaVersion = "2.0.0")
            val ex = assertThrows(IllegalArgumentException::class.java) {
                parser.parse(Buffer().write(v2Bytes))
            }
            assertTrue(
                ex.message?.contains("Unsupported novel catalog schema version") == true,
                "Expected schema version error for len=$collisionLen, got: ${ex.message}",
            )
        }
    }

    @Test
    fun `parser handles gzip, truncation, pluginCount rules, deduplication, and store detection`() {
        val dupPlugins = listOf(
            NetworkNovelCatalog.Plugin(
                id = "dup",
                name = "Dup",
                version = "1.0.0",
                lang = "English",
                scriptUrl = "https://cdn.example/dup-1.js",
            ),
            NetworkNovelCatalog.Plugin(
                id = "dup",
                name = "Dup",
                version = "1.3.0",
                lang = "English",
                scriptUrl = "https://cdn.example/dup-2.js",
            ),
        )
        // pluginCount == 0 with non-empty plugins stays allowed for legacy indices
        val zeroCountRaw = encodeNovelCatalog(pluginCount = 0, plugins = dupPlugins)
        val parsed = parser.parse(Buffer().write(gzip(zeroCountRaw)))
        assertEquals(1, parsed.plugins.size)
        assertEquals("1.3.0", parsed.plugins.single().version)

        // Mismatched pluginCount rejected
        assertThrows(IllegalArgumentException::class.java) {
            parser.parse(Buffer().write(encodeNovelCatalog(pluginCount = 5, plugins = dupPlugins)))
        }
        // Negative pluginCount rejected
        assertThrows(IllegalArgumentException::class.java) {
            parser.parse(Buffer().write(encodeNovelCatalog(pluginCount = -1, plugins = dupPlugins)))
        }
        // Truncated gzip rejected
        assertThrows(IOException::class.java) {
            parser.parse(Buffer().write(byteArrayOf(0x1F.toByte(), 0x8B.toByte(), 0x08, 0x00, 0x01, 0x02)))
        }
        // JSON object rejected
        assertThrows(IllegalArgumentException::class.java) {
            parser.parse(Buffer().writeUtf8("""{"plugins":[]}"""))
        }

        val fonteStore = ExtensionStore(
            indexUrl = "https://raw.githubusercontent.com/example/novel-fonte-extensoes/main/index.pb",
            name = "Custom Repo",
            badgeLabel = "EXT",
            signingKey = "",
            contact = ExtensionStore.Contact(website = "https://example.invalid", discord = null),
            isLegacy = false,
            extensionListUrl = null,
        )
        assertTrue(NovelCatalogParser.isNovelExtensionStore(fonteStore))
    }

    // ------------------------------------------------------------------
    // ExtensionStoreService
    // ------------------------------------------------------------------

    @Test
    fun `store service decodes 0x0A colliding NovelIndex, falls back to plugins json, and skips BOM`() = runTest {
        val url60 = "https://example.com/repo60/index.pb"
        val raw60 = encodeNovelCatalog(name = "A".repeat(60))
        val url91 = "https://example.com/repo91/index.pb"
        val raw91 = encodeNovelCatalog(name = "B".repeat(91))
        val baseFallback = "https://example.com/novel-fonte-extensoes"
        val pluginsJsonUrl = "$baseFallback/plugins.json"
        val pluginsJsonPayload = utf8Bom(
            """[{"id":"nm","name":"Novel Mania","site":"https://novelmania.example","lang":"pt-BR","version":"1.0.0","url":"https://cdn.example/nm.js"}]""",
        )
        val newlineHtmlUrl = "https://example.com/err/index.pb"
        val newlineHtml = "\n<!DOCTYPE html><html><body>Error</body></html>".toByteArray(Charsets.UTF_8)

        val service = createStoreService(
            mapOf(
                url60 to gzip(raw60),
                url91 to raw91,
                pluginsJsonUrl to pluginsJsonPayload,
                newlineHtmlUrl to newlineHtml,
            ),
        )

        val store60 = service.fetch(url60).getOrThrow()
        assertEquals("NOVEL_REPO", store60.signingKey)
        assertEquals("A".repeat(60), store60.name)

        val store91 = service.fetch(url91).getOrThrow()
        assertEquals("NOVEL_REPO", store91.signingKey)
        assertEquals("B".repeat(91), store91.name)

        val storeJson = service.fetch(baseFallback).getOrThrow()
        assertEquals("NOVEL_REPO", storeJson.signingKey)
        assertEquals(pluginsJsonUrl, storeJson.indexUrl)
        assertEquals("Project Nox Novels", storeJson.name)

        val htmlResult = service.fetch(newlineHtmlUrl)
        assertTrue(htmlResult.isFailure)
        assertTrue(htmlResult.exceptionOrNull()?.message?.contains("HTML/XML") == true)
    }

    // ------------------------------------------------------------------
    // NovelExtensionManager URL policy
    // ------------------------------------------------------------------

    @Test
    fun `isAllowedNovelScriptUrl accepts brackets and Cyrillic while blocking unsafe schemes`() {
        assertTrue(isAllowedNovelScriptUrl("https://raw.githubusercontent.com/org/repo/main/plugins/CentralNovel[lightnovelwp].js"))
        assertTrue(isAllowedNovelScriptUrl("https://cdn.example/Illusia[fictioneer].js"))
        assertTrue(isAllowedNovelScriptUrl("https://cdn.example/СвободныйМирРанобэ[ifreedom].js"))
        assertTrue(isAllowedNovelScriptUrl("https://cdn.example/My%20Plugin%5Btag%5D.js"))
        assertTrue(isAllowedNovelScriptUrl("http://127.0.0.1:8080/local.js"))
        assertTrue(isAllowedNovelScriptUrl("http://localhost:3000/local.js"))

        assertFalse(isAllowedNovelScriptUrl("file:///etc/passwd"))
        assertFalse(isAllowedNovelScriptUrl("javascript:alert(1)"))
        assertFalse(isAllowedNovelScriptUrl("data:text/javascript,alert(1)"))
        assertFalse(isAllowedNovelScriptUrl("ftp://cdn.example/plugin.js"))
        assertFalse(isAllowedNovelScriptUrl("http://remote.example/plugin.js"))
        assertFalse(isAllowedNovelScriptUrl(""))
        assertFalse(isAllowedNovelScriptUrl("https://"))
    }

    // ------------------------------------------------------------------
    // NovelDocumentBridge
    // ------------------------------------------------------------------

    @Test
    fun `NovelDocumentBridge parses markers, sanitizes filenames, and validates magic headers`() {
        val html = """
            <div data-nox-document="epub"
                 data-url="https://cdn.example/download?id=1&amp;token=abc"
                 data-filename="../../evil:name?.epub"
                 data-referer="https://source.example/novel">
              <p>Fallback</p>
            </div>
        """.trimIndent()
        val marker = NovelDocumentBridge.parseMarker(html)
        assertNotNull(marker)
        assertEquals(NovelDocumentKind.EPUB, marker!!.kind)
        assertEquals("https://cdn.example/download?id=1&token=abc", marker.url)
        assertEquals("https://source.example/novel", marker.referer)
        assertFalse(marker.filename.contains(".."))
        assertTrue(marker.filename.endsWith(".epub"))

        val pdfMarker = NovelDocumentBridge.parseMarker(
            "<div data-nox-document='pdf' data-url='https://cdn.example/vol1'></div>",
        )
        assertNotNull(pdfMarker)
        assertEquals(NovelDocumentKind.PDF, pdfMarker!!.kind)
        assertEquals("vol1.pdf", pdfMarker.filename)

        assertNull(NovelDocumentBridge.parseMarker("<div data-nox-document='exe' data-url='https://cdn.example/a'></div>"))
        assertNull(NovelDocumentBridge.parseMarker("<div data-nox-document='pdf' data-url='javascript:alert(1)'></div>"))
        assertNull(NovelDocumentBridge.parseMarker("<p>Normal chapter text</p>"))

        assertTrue(NovelDocumentBridge.isValidMagic(byteArrayOf(0x50, 0x4B, 0x03, 0x04, 0x00), NovelDocumentKind.EPUB))
        assertFalse(NovelDocumentBridge.isValidMagic(byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D), NovelDocumentKind.EPUB))
        assertTrue(NovelDocumentBridge.isValidMagic(byteArrayOf(0x25, 0x50, 0x44, 0x46, 0x2D, 0x31), NovelDocumentKind.PDF))
        assertFalse(NovelDocumentBridge.isValidMagic(byteArrayOf(0x50, 0x4B, 0x03, 0x04), NovelDocumentKind.PDF))
    }

    // ------------------------------------------------------------------
    // NovelSourceWrapper PT-BR status, dates, and chapter parsing
    // ------------------------------------------------------------------

    @Test
    fun `NovelSourceWrapper maps PT-BR statuses accurately`() {
        assertEquals(SManga.ONGOING, NovelSourceWrapper.parseNovelStatus("Em andamento"))
        assertEquals(SManga.ONGOING, NovelSourceWrapper.parseNovelStatus("em lançamento"))
        assertEquals(SManga.ONGOING, NovelSourceWrapper.parseNovelStatus("Publicando"))
        assertEquals(SManga.ONGOING, NovelSourceWrapper.parseNovelStatus("Ativo"))
        assertEquals(SManga.ONGOING, NovelSourceWrapper.parseNovelStatus("ongoing"))

        assertEquals(SManga.COMPLETED, NovelSourceWrapper.parseNovelStatus("Completo"))
        assertEquals(SManga.COMPLETED, NovelSourceWrapper.parseNovelStatus("completa"))
        assertEquals(SManga.COMPLETED, NovelSourceWrapper.parseNovelStatus("Concluído"))
        assertEquals(SManga.COMPLETED, NovelSourceWrapper.parseNovelStatus("concluido"))
        assertEquals(SManga.COMPLETED, NovelSourceWrapper.parseNovelStatus("Finalizado"))
        assertEquals(SManga.COMPLETED, NovelSourceWrapper.parseNovelStatus("Completed"))

        assertEquals(SManga.ON_HIATUS, NovelSourceWrapper.parseNovelStatus("Hiato"))
        assertEquals(SManga.ON_HIATUS, NovelSourceWrapper.parseNovelStatus("em hiato"))
        assertEquals(SManga.ON_HIATUS, NovelSourceWrapper.parseNovelStatus("Pausado"))
        assertEquals(SManga.ON_HIATUS, NovelSourceWrapper.parseNovelStatus("hiatus"))

        assertEquals(SManga.CANCELLED, NovelSourceWrapper.parseNovelStatus("Cancelado"))
        assertEquals(SManga.CANCELLED, NovelSourceWrapper.parseNovelStatus("cancelada"))
        assertEquals(SManga.CANCELLED, NovelSourceWrapper.parseNovelStatus("Dropado"))
        assertEquals(SManga.CANCELLED, NovelSourceWrapper.parseNovelStatus("Abandonado"))
        assertEquals(SManga.CANCELLED, NovelSourceWrapper.parseNovelStatus("dropped"))

        assertEquals(SManga.UNKNOWN, NovelSourceWrapper.parseNovelStatus("desconhecido"))
        assertEquals(SManga.UNKNOWN, NovelSourceWrapper.parseNovelStatus(null))
    }

    @Test
    fun `NovelSourceWrapper parses PT-BR and ISO release dates deterministically`() {
        val expectedMay5 = LocalDate.of(2025, 5, 5).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val expectedMar15 = LocalDate.of(2025, 3, 15).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()
        val expectedMar15Time = LocalDateTime.of(2025, 3, 15, 14, 30, 0).toInstant(ZoneOffset.UTC).toEpochMilli()
        val expectedJan12 = LocalDate.of(2025, 1, 12).atStartOfDay(ZoneOffset.UTC).toInstant().toEpochMilli()

        assertEquals(expectedMar15, NovelSourceWrapper.parseNovelReleaseTime(JsonPrimitive("15/03/2025")))
        assertEquals(expectedMar15Time, NovelSourceWrapper.parseNovelReleaseTime(JsonPrimitive("15/03/2025 14:30")))
        assertEquals(expectedMay5, NovelSourceWrapper.parseNovelReleaseTime(JsonPrimitive("5 de maio de 2025")))
        assertEquals(expectedJan12, NovelSourceWrapper.parseNovelReleaseTime(JsonPrimitive("12 de Janeiro de 2025")))
        assertEquals(expectedMay5, NovelSourceWrapper.parseNovelReleaseTime(JsonPrimitive("2025-05-05")))
        assertEquals(1_700_000_000_000L, NovelSourceWrapper.parseNovelReleaseTime(JsonPrimitive(1_700_000_000L)))
        assertEquals(0L, NovelSourceWrapper.parseNovelReleaseTime(JsonNull))
        assertEquals(0L, NovelSourceWrapper.parseNovelReleaseTime(JsonPrimitive("invalid date")))
    }

    @Test
    fun `NovelSourceWrapper preserves duplicate titles with distinct URLs and handles null or decimal chapters`() {
        val chaptersJson: JsonArray = buildJsonArray {
            add(
                buildJsonObject {
                    put("name", "Prólogo")
                    put("path", "/vol-1/prologo")
                    put("chapterNumber", 0)
                    put("releaseTime", "10/01/2025")
                },
            )
            add(
                buildJsonObject {
                    put("name", "Extra")
                    put("path", "/vol-1/extra-a")
                    put("chapterNumber", "12,5")
                },
            )
            add(
                buildJsonObject {
                    put("name", "Extra")
                    put("path", "/vol-2/extra-b")
                    put("chapterNumber", 12.5)
                },
            )
            add(
                buildJsonObject {
                    put("name", JsonNull)
                    put("path", "/vol-2/epilogo")
                    put("chapterNumber", JsonNull)
                    put("releaseTime", JsonNull)
                },
            )
            add(
                buildJsonObject {
                    put("name", "Blank path skipped")
                    put("path", "   ")
                },
            )
            add(JsonNull)
            add(
                buildJsonObject {
                    put("name", "Non-finite ignored")
                    put("path", "/vol-2/inf")
                    put("chapterNumber", "Infinity")
                },
            )
        }

        val chapters = NovelSourceWrapper.parseNovelChapters(chaptersJson)
        assertEquals(5, chapters.size)
        assertEquals(0f, chapters[0].chapter_number)
        assertTrue(chapters[0].date_upload > 0L)
        assertEquals("Extra", chapters[1].name)
        assertEquals("/vol-1/extra-a", chapters[1].url)
        assertEquals(12.5f, chapters[1].chapter_number)
        assertEquals("Extra", chapters[2].name)
        assertEquals("/vol-2/extra-b", chapters[2].url)
        assertEquals(12.5f, chapters[2].chapter_number)
        assertEquals("Chapter", chapters[3].name)
        assertEquals(-1f, chapters[3].chapter_number)
        assertEquals(-1f, chapters[4].chapter_number)
    }

    // ------------------------------------------------------------------
    // NovelJsDomStore & Runtime polyfill contracts
    // ------------------------------------------------------------------

    @Test
    fun `NovelJsDomStore preserves text nodes in contents, supports xmlMode, and keeps linebreaks on mutations`() {
        val store = NovelJsDomStore()

        val htmlDoc = store.loadDocument("<div id='s'>Intro <b>Bold</b> outro</div>")
        val divHandle = store.select(htmlDoc, "#s").single()
        val contentHandles = store.contents(divHandle)
        assertEquals(3, contentHandles.size)
        assertTrue(store.isTextNode(contentHandles[0]))
        assertFalse(store.isTextNode(contentHandles[1]))
        assertTrue(store.isTextNode(contentHandles[2]))
        assertEquals("Intro ", store.getText(contentHandles[0]))
        assertEquals("Bold", store.getText(contentHandles[1]))
        assertEquals(" outro", store.getText(contentHandles[2]))

        // replaceWith("\n") and after("\n") must preserve newline text nodes
        val brDoc = store.loadDocument("<div id='c'><p>One</p><br/><p>Two</p></div>")
        val brHandle = store.select(brDoc, "br").single()
        store.replaceWith(brHandle, "\n")
        val p1 = store.select(brDoc, "p").first()
        store.after(p1, "\n")
        val container = store.select(brDoc, "#c").single()
        assertEquals("One\n\nTwo", store.getText(container))

        // Multi-node replaceWith must keep forward order
        val multiDoc = store.loadDocument("<div id='m'><span id='t'>X</span></div>")
        val target = store.select(multiDoc, "#t").single()
        store.replaceWith(target, "<b>A</b><i>B</i>")
        assertEquals("<b>A</b><i>B</i>", store.getHtml(store.select(multiDoc, "#m").single()))

        // XML mode via parameter and prefix preserves case-sensitive tags and root parent traversal
        val xmlPayload = "<feed><entry><myTag>hello</myTag></entry></feed>"
        for (docHandle in listOf(
            store.loadDocument(xmlPayload, xmlMode = true),
            store.loadDocument(NovelJsDomStore.XML_MODE_PREFIX + xmlPayload),
        )) {
            val tagHandle = store.select(docHandle, "myTag").single()
            assertEquals("myTag", store.getTagName(tagHandle))
            val entryHandle = store.parent(tagHandle)
            assertTrue(entryHandle >= 0)
            assertEquals("entry", store.getTagName(entryHandle))
            val feedHandle = store.parent(entryHandle)
            assertTrue(feedHandle >= 0, "XML root <feed> must remain reachable via parent()")
            assertEquals("feed", store.getTagName(feedHandle))
        }
    }

    @Test
    fun `NovelJsRuntime bootstrap and modules expose required polyfills and cheerio extensions`() {
        val bootstrap = NovelJsRuntime.bootstrapScript
        assertTrue(bootstrap.contains("Symbol.iterator"))
        assertTrue(bootstrap.contains("iterable.forEach"))
        assertTrue(bootstrap.contains("iso-8859-1"))
        assertTrue(bootstrap.contains("windows-1252"))
        assertTrue(bootstrap.contains("latin1"))

        val modules = NovelJsModuleRegistry().modules().associateBy { it.name }
        val cheerio = modules["cheerio.js"]?.script.orEmpty()
        assertTrue(cheerio.contains("makeRawNode"))
        assertTrue(cheerio.contains("contentToHtml"))
        assertTrue(cheerio.contains("__NOX_XML__"))
        assertTrue(cheerio.contains("typeof name === \"object\""))
        assertTrue(cheerio.contains("\"children\""))
        assertTrue(cheerio.contains("domContents"))

        val dayjsFallback = modules["dayjs.js"]?.script.orEmpty()
        assertTrue(dayjsFallback.contains("janeiro"))
        assertTrue(dayjsFallback.contains("date: function"))
        assertTrue(dayjsFallback.contains("month: function"))
        assertTrue(dayjsFallback.contains("year: function"))
        assertTrue(dayjsFallback.contains("day: function"))
        assertTrue(dayjsFallback.contains("if (k === \"second\") return 1000;"))
    }

    @Test
    fun `R28-16 URL polyfill exposes hostname host port protocol origin search hash and handles hash before query`() {
        val bootstrap = NovelJsRuntime.bootstrapScript
        assertTrue(bootstrap.contains("function __parseUrlFields(self, resolved)"))
        assertTrue(bootstrap.contains("var qValid = qi >= 0 && (hi < 0 || qi < hi);"))
        assertTrue(bootstrap.contains("self.protocol = m[1].toLowerCase();"))
        assertTrue(bootstrap.contains("self.hostname = ipv6;"))
        assertTrue(bootstrap.contains("self.hostname = hostPart.substring(0, colonP).toLowerCase();"))
        assertTrue(bootstrap.contains("self.port = hostPart.substring(colonP + 1);"))
        assertTrue(bootstrap.contains("self.origin = self.host ? (self.protocol + '//' + self.host) : 'null';"))
        assertTrue(bootstrap.contains("Object.defineProperty(URL.prototype, 'search'"))
        assertTrue(bootstrap.contains("Object.defineProperty(URL.prototype, 'hash'"))
        assertTrue(bootstrap.contains("__parseUrlFields(this, __native.resolveUrl(String(v), null))"))
    }
}
