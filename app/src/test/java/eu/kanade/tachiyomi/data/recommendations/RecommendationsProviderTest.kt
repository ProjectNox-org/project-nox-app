package eu.kanade.tachiyomi.data.recommendations

import com.sun.net.httpserver.HttpServer
import okhttp3.OkHttpClient
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import java.net.InetSocketAddress

class RecommendationsProviderTest {

    @Test
    fun `AniList, MyAnimeList, and MangaUpdates providers work without favorite for tracked and untracked works`() = runBlocking {
        val seenPaths = mutableListOf<String>()
        val server = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server.createContext("/") { ex ->
            val path = ex.requestURI.path + (ex.requestURI.query?.let { "?$it" } ?: "")
            seenPaths += path
            val body = when {
                ex.requestURI.path.startsWith("/graphql") -> """
                    {
                      "data": {
                        "Page": {
                          "media": [
                            {
                              "title": {"romaji": "Sinui Tap", "english": "Tower of God", "native": "신의 탑"},
                              "synonyms": [],
                              "recommendations": {
                                "edges": [
                                  {
                                    "node": {
                                      "mediaRecommendation": {
                                        "countryOfOrigin": "KR",
                                        "siteUrl": "https://anilist.co/manga/105778",
                                        "title": {"romaji": "Na Honjaman Level Up", "english": "Solo Leveling", "native": "나 혼자만 레벨업"},
                                        "synonyms": [],
                                        "coverImage": {"large": "https://img.example.org/sl.jpg"}
                                      }
                                    }
                                  }
                                ]
                              }
                            }
                          ]
                        }
                      }
                    }
                """.trimIndent()
                ex.requestURI.path == "/v4/anime" -> """
                    {"data": [{"mal_id": 52991, "title": "Sousou no Frieren"}]}
                """.trimIndent()
                ex.requestURI.path == "/v4/anime/52991/recommendations" -> """
                    {
                      "data": [
                        {
                          "entry": {
                            "title": "Dungeon Meshi",
                            "url": "https://myanimelist.net/anime/52701",
                            "images": {"webp": {"image_url": "https://img.example.org/dm.webp"}}
                          }
                        }
                      ]
                    }
                """.trimIndent()
                ex.requestURI.path == "/v1/series/search" -> """
                    {"results": [{"hit_title": "Tower of God", "record": {"series_id": 123456, "title": "Tower of God"}}]}
                """.trimIndent()
                ex.requestURI.path == "/v1/series/123456" -> """
                    {
                      "recommendations": [
                        {
                          "series_name": "Omniscient Reader's Viewpoint",
                          "series_url": "https://www.mangaupdates.com/series/abc",
                          "series_image": {"url": {"original": "https://img.example.org/orv.jpg"}}
                        }
                      ],
                      "category_recommendations": [
                        {
                          "series_name": "The Beginning After the End",
                          "series_url": "https://www.mangaupdates.com/series/def",
                          "series_image": {"url": {"original": "https://img.example.org/tbate.jpg"}}
                        }
                      ]
                    }
                """.trimIndent()
                else -> """{"data": []}"""
            }
            val bytes = body.toByteArray()
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        server.start()
        try {
            val baseUrl = "http://127.0.0.1:${server.address.port}"
            val client = OkHttpClient()

            val ani = AniListRecommendationProvider(client = client, endpoint = "$baseUrl/graphql")
            val aniRecs = ani.fetch(title = "Tower of God", mediaKind = RecommendationMediaKind.MANGA, linkedRemoteId = null)
            assertEquals(1, aniRecs.size)
            assertEquals("Solo Leveling", aniRecs.single().title)
            assertEquals("AniList", aniRecs.single().providerName)

            val mal = MyAnimeListRecommendationProvider(client = client, endpoint = "$baseUrl/v4/")
            val malRecs = mal.fetch(title = "Sousou no Frieren", mediaKind = RecommendationMediaKind.ANIME, linkedRemoteId = null)
            assertEquals(1, malRecs.size)
            assertEquals("Dungeon Meshi", malRecs.single().title)

            val mu = MangaUpdatesRecommendationProvider(client = client, endpoint = "$baseUrl/v1/")
            val muRecs = mu.fetch(title = "Tower of God", linkedRemoteId = null)
            assertEquals(1, muRecs.community.size)
            assertEquals("Omniscient Reader's Viewpoint", muRecs.community.single().title)
            assertEquals(1, muRecs.similar.size)
            assertEquals("The Beginning After the End", muRecs.similar.single().title)

            assertTrue(seenPaths.any { it.startsWith("/graphql") })
            assertTrue(seenPaths.any { it.startsWith("/v4/anime/52991/recommendations") })
            assertTrue(seenPaths.any { it == "/v1/series/123456" })
        } finally {
            server.stop(0)
        }
    }
}
