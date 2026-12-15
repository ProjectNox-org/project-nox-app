package eu.kanade.tachiyomi.data.track.novellist

import eu.kanade.tachiyomi.data.database.models.Track
import io.mockk.every
import io.mockk.spyk
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class NovelListTrackerTest {

    @Test
    fun `search parses novels and gracefully handles 503 failure`() = runBlocking {
        val tracker = spyk(NovelList(101L))
        assertTrue(tracker.supportsNovelOnly)

        val payload = """
            [{
              "id":"uuid-1234",
              "slug":"omniscient-reader",
              "english_title":"Omniscient Reader's Viewpoint",
              "raw_title":"전지적 독자 시점",
              "cover_image_link":"https://cdn.example/orv.webp",
              "description":"Novel synopsis",
              "status":"Completed"
            }]
        """.trimIndent()
        val okClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body(payload.toResponseBody()).build()
        }.build()
        every { tracker.client } returns okClient

        val results = tracker.search("Omniscient Reader")
        assertEquals(1, results.size)
        assertEquals("Omniscient Reader's Viewpoint", results.first().title)
        assertEquals("https://www.novellist.co/novels/omniscient-reader#uuid-1234", results.first().tracking_url)
        assertEquals("Completed", results.first().publishing_status)

        val errClient = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(503)
                .message("Unavailable").body("error".toResponseBody()).build()
        }.build()
        every { tracker.client } returns errClient
        assertEquals(emptyList<Any>(), tracker.search("Omniscient"))
    }

    @Test
    fun `refresh maps remote status chapter count and score safely`() = runBlocking {
        val tracker = spyk(NovelList(101L))
        val client = OkHttpClient.Builder().addInterceptor { chain ->
            Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1).code(200)
                .message("OK").body("""{"status":"COMPLETED","chapter_count":"551","rating":"9"}""".toResponseBody()).build()
        }.build()
        every { tracker.client } returns client
        every { tracker.getPassword() } returns "jwt-token"

        val updated = tracker.refresh(
            Track.create(101L).apply {
                tracking_url = "https://www.novellist.co/novels/orv#uuid-1234"
            },
        )
        assertEquals(NovelList.COMPLETED, updated.status)
        assertEquals(551.0, updated.last_chapter_read)
        assertEquals(9.0, updated.score)
    }
}
