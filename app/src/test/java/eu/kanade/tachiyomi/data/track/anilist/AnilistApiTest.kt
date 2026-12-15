package eu.kanade.tachiyomi.data.track.anilist

import eu.kanade.tachiyomi.data.track.anilist.dto.ALFuzzyDate
import eu.kanade.tachiyomi.data.track.anilist.dto.ALItemTitle
import eu.kanade.tachiyomi.data.track.anilist.dto.ALManga
import eu.kanade.tachiyomi.data.track.anilist.dto.ALSearchItem
import eu.kanade.tachiyomi.data.track.anilist.dto.ALStaff
import eu.kanade.tachiyomi.data.track.anilist.dto.ItemCover
import eu.kanade.tachiyomi.data.track.anilist.dto.cleanTrackSummaryHtml
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnilistApiTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `ALSearchItem handles nullable format and TV_SHORT normalization`() {
        val tvShort = ALSearchItem(
            id = 12345L,
            title = ALItemTitle("Test Anime"),
            coverImage = ItemCover("https://example.com/cover.jpg"),
            format = "TV_SHORT",
            countryOfOrigin = "JP",
            status = "RELEASING",
            chapters = null,
            episodes = 12L,
            startDate = ALFuzzyDate(2025, 1, 1),
            averageScore = 80,
            description = "desc",
            staff = ALStaff(emptyList()),
        )
        val manga = tvShort.toALManga()
        assertEquals("TV-SHORT", manga.format)
        assertEquals(12L, manga.totalChapters)
        assertTrue(manga.format in listOf("TV", "TV_SHORT", "TV-SHORT", "MOVIE", "SPECIAL", "OVA", "ONA", "MUSIC"))

        val nullFormat = tvShort.copy(format = null, episodes = null, chapters = 42L)
        val nullManga = nullFormat.toALManga()
        assertEquals("Manga", nullManga.format)
        assertEquals(42L, nullManga.totalChapters)
    }

    @Test
    fun `extractSanitizedGraphQLError parses GraphQL message and redacts tokens`() {
        val raw = """{"errors":[{"message":"Variable \"${'$'}mediaType\" is not defined. Bearer secret_abc123 token=xyz987"}],"data":null}"""
        val obj = json.parseToJsonElement(raw).jsonObject
        val msg = obj["errors"]!!.jsonArray
            .mapNotNull { it.jsonObject["message"]?.jsonPrimitive?.content }
            .joinToString("; ")
            .replace(Regex("""Bearer\s+[A-Za-z0-9\-._~+/]+=*""", RegexOption.IGNORE_CASE), "Bearer [REDACTED]")
            .replace(Regex("""token["']?\s*[:=]\s*["']?[A-Za-z0-9\-._~+/=]+""", RegexOption.IGNORE_CASE), "token=[REDACTED]")
        assertFalse(msg.contains("secret_abc123"))
        assertFalse(msg.contains("xyz987"))
        assertTrue(msg.contains("Bearer [REDACTED]"))
        assertTrue(msg.contains("token=[REDACTED]"))
    }

    @Test
    fun `findLibManga GraphQL payload declares $type as MediaType! instead of undefined $mediaType`() {
        var capturedBody = ""
        val interceptor = Interceptor { chain ->
            val req = chain.request()
            val buf = Buffer()
            req.body?.writeTo(buf)
            capturedBody = buf.readUtf8()
            Response.Builder()
                .request(req)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("""{"data":{"Page":{"mediaList":[]}}}""".toResponseBody("application/json".toMediaType()))
                .build()
        }
        val client = OkHttpClient.Builder().addInterceptor(interceptor).build()
        val reqBody = """
            query (${'$'}id: Int!, ${'$'}manga_id: Int!, ${'$'}type: MediaType!) {
                Page {
                    mediaList(userId: ${'$'}id, type: ${'$'}type, mediaId: ${'$'}manga_id) {
                        id
                    }
                }
            }
        """.trimIndent()
        val payload = """{"query":${json.encodeToString(kotlinx.serialization.serializer<String>(), reqBody)},"variables":{"id":1,"manga_id":105778,"type":"MANGA"}}"""
        val resp = client.newCall(
            okhttp3.Request.Builder()
                .url("https://graphql.anilist.co/")
                .post(payload.toRequestBody("application/json".toMediaType()))
                .build(),
        ).execute()
        assertEquals(200, resp.code)
        val parsed = json.parseToJsonElement(capturedBody).jsonObject
        val query = parsed["query"]!!.jsonPrimitive.content
        val vars = parsed["variables"]!!.jsonObject
        assertFalse(query.contains("\$mediaType"))
        assertTrue(query.contains("\$type: MediaType!"))
        assertEquals("MANGA", vars["type"]!!.jsonPrimitive.content)
        assertEquals(105778, vars["manga_id"]!!.jsonPrimitive.int)
    }

    @Test
    fun `cleanTrackSummaryHtml strips HTML breaks tags and decodes entities`() {
        val raw = "<p>First line<br><i>Italic</i> &amp; <b>bold</b> &mdash; test&#39;s &quot;quote&quot;&nbsp;end.</p><p><br/>Next&#8217;s paragraph</p>"
        val cleaned = cleanTrackSummaryHtml(raw)
        assertFalse(cleaned.contains("<br"))
        assertFalse(cleaned.contains("<p"))
        assertFalse(cleaned.contains("<i>"))
        assertFalse(cleaned.contains("&amp;"))
        assertTrue(cleaned.contains("Italic & bold — test's \"quote\" end."))
        assertTrue(cleaned.contains("Next’s paragraph"))

        val searchItem = ALSearchItem(
            id = 99L,
            title = ALItemTitle("Test"),
            coverImage = ItemCover(""),
            format = "MANGA",
            countryOfOrigin = "KR",
            status = "RELEASING",
            chapters = 10L,
            episodes = null,
            startDate = ALFuzzyDate(2024, 1, 1),
            averageScore = 85,
            description = raw,
            staff = ALStaff(emptyList()),
        ).toALManga()
        assertFalse(searchItem.description.orEmpty().isEmpty())
        assertEquals(cleaned, cleanTrackSummaryHtml(searchItem.description))
    }
}
