package eu.kanade.tachiyomi.data.track.ranobedb

import eu.kanade.tachiyomi.data.track.model.TrackSearch
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class RanobeDbBookSummaryTest {

    private val tracker = RanobeDb(102L)
    private val parser = RanobeDb::class.java.getDeclaredMethod("parseBookSummary", JsonObject::class.java)
        .apply { isAccessible = true }

    private fun parse(book: String): TrackSearch? =
        parser.invoke(tracker, Json.parseToJsonElement(book).jsonObject) as TrackSearch?

    @Test
    fun `tracker is strictly novel-only`() {
        assertTrue(tracker.supportsNovelOnly)
    }

    @Test
    fun `maps book identity cover and distinct alternate titles in source order`() {
        val result = requireNotNull(
            parse(
                """
                {"id":42,"title":"English","title_orig":"Original","romaji":"Romanized","romaji_orig":"Original",
                 "image":{"filename":"cover.jpg"}}
                """.trimIndent(),
            ),
        )

        assertEquals(102L, result.tracker_id)
        assertEquals(42L, result.remote_id)
        assertEquals("English", result.title)
        assertEquals("https://ranobedb.org/book/42", result.tracking_url)
        assertEquals("https://images.ranobedb.org/cover.jpg", result.cover_url)
        assertEquals(listOf("Original", "Romanized"), result.alternativeTitles)
    }

    @Test
    fun `uses romaji when title is null and ignores blank aliases and unusable images`() {
        for (image in listOf("null", "{}", """{"filename":" "}""")) {
            val result = requireNotNull(
                parse("""{"id":"7","title":null,"romaji":"Name","title_orig":" ","image":$image}"""),
            )

            assertEquals("Name", result.title)
            assertEquals(emptyList<String>(), result.alternativeTitles)
            assertEquals("", result.cover_url)
        }
    }

    @Test
    fun `rejects summaries without a usable book id or title`() {
        for (book in listOf("""{"title":"Name"}""", """{"id":"invalid","title":"Name"}""", """{"id":1}""")) {
            assertNull(parse(book))
        }
    }

    @Test
    fun `search parses api payload and gracefully handles HTTP 403 error`() = runBlocking {
        val okSpy = spyk(RanobeDb(102L))
        val okClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body("""{"books":[{"id":36953,"title":"Mushoku Tensei"}]}""".toResponseBody()).build()
        }.build()
        every { okSpy.client } returns okClient
        every { okSpy.getPassword() } returns ""
        val hits = okSpy.search("Mushoku")
        assertEquals(listOf("Mushoku Tensei"), hits.map { it.title })

        val failClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(403)
                .message("Forbidden").body("Cloudflare".toResponseBody()).build()
        }.build()
        every { okSpy.client } returns failClient
        assertEquals(emptyList<TrackSearch>(), okSpy.search("Mushoku"))

        val form = RanobeDbSuperForm.encode(1, "Reading", 8.0, "2026-01-01", null, RanobeDb.ACTION_ADD)
        assertTrue(form.contains("\"Reading\"") && form.contains("2026-01-01"))
    }
}
