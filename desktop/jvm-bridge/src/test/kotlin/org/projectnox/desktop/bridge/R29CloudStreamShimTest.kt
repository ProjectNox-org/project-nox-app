package org.projectnox.desktop.bridge

import com.lagradost.cloudstream3.APIHolder
import com.lagradost.cloudstream3.newMovieLoadResponse
import com.lagradost.cloudstream3.utils.ExtractorLinkType
import com.lagradost.cloudstream3.utils.INFER_TYPE
import com.lagradost.cloudstream3.utils.newExtractorLink
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class R29CloudStreamShimTest {

    @Test
    fun `inferType infers m3u8 dash magnet and video in newExtractorLink`() = runBlocking {
        val hls = newExtractorLink("Src", "HLS", "https://cdn.example/master.m3u8", INFER_TYPE)
        val dash = newExtractorLink("Src", "DASH", "https://cdn.example/manifest.mpd", INFER_TYPE)
        val mp4 = newExtractorLink("Src", "MP4", "https://cdn.example/video.mp4", INFER_TYPE)
        val mag = newExtractorLink("Src", "MAG", "magnet:?xt=urn:btih:abc", INFER_TYPE)

        assertEquals(ExtractorLinkType.M3U8, hls.type)
        assertTrue(hls.isM3u8)
        assertEquals(ExtractorLinkType.DASH, dash.type)
        assertEquals(ExtractorLinkType.VIDEO, mp4.type)
        assertEquals(ExtractorLinkType.MAGNET, mag.type)
    }

    @Test
    fun `builtin dailymotion extractors are preregistered in APIHolder`() {
        val hosts = APIHolder.allExtractors.map { it.mainUrl }
        assertTrue(hosts.any { it.contains("dailymotion.com") }, "Expected Dailymotion extractor registered, got $hosts")
        assertTrue(hosts.any { it.contains("dai.ly") }, "Expected DailymotionShort extractor registered, got $hosts")
    }

    @Test
    fun `niceResponse headers uses okhttp3 Headers and preserves multi-value set-cookie`() {
        val hdrs = okhttp3.Headers.Builder()
            .add("Set-Cookie", "a=1; Path=/")
            .add("Set-Cookie", "b=2; Path=/")
            .build()
        val resp = com.lagradost.nicehttp.NiceResponse("https://example.test", 200, "ok", headers = hdrs)
        assertEquals(2, resp.headers.values("Set-Cookie").size)
        assertEquals("1", resp.cookies["a"])
        assertEquals("2", resp.cookies["b"])
    }

    @Test
    fun `movieLoadResponse contentRating extractorData and addActors ABI match CS3`() = runBlocking {
        val api = object : com.lagradost.cloudstream3.MainAPI() {}
        val mov = api.newMovieLoadResponse("Test", "https://example.test/m", com.lagradost.cloudstream3.TvType.Movie, 42 as Any?) {
            contentRating = "PG-13"
            comingSoon = false
            with(com.lagradost.cloudstream3.LoadResponse.Companion) {
                addActors(listOf("Alice", com.lagradost.cloudstream3.Actor("Bob")))
            }
        }
        assertEquals("PG-13", mov.contentRating)
        assertEquals("42", mov.dataUrl)
        assertEquals(2, mov.actors?.size)
        val link = com.lagradost.cloudstream3.utils.ExtractorLink("S", "N", "https://example.test/v.mp4")
        link.extractorData = "meta"
        assertEquals("meta", link.extractorData)
    }
}
