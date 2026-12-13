package eu.kanade.tachiyomi.data.recommendations

import com.sun.net.httpserver.HttpServer
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.data.track.TrackerManager
import eu.kanade.tachiyomi.data.track.anilist.Anilist
import eu.kanade.tachiyomi.data.track.mangaupdates.MangaUpdates
import eu.kanade.tachiyomi.data.track.myanimelist.MyAnimeList
import eu.kanade.tachiyomi.network.NetworkHelper
import eu.kanade.tachiyomi.source.CatalogueSource
import eu.kanade.tachiyomi.source.INovelSource
import eu.kanade.tachiyomi.source.Source
import eu.kanade.tachiyomi.source.model.FilterList
import eu.kanade.tachiyomi.source.model.MangasPage
import eu.kanade.tachiyomi.source.model.SManga
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.flow.toList
import kotlinx.coroutines.runBlocking
import okhttp3.OkHttpClient
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import tachiyomi.domain.library.model.LibraryManga
import tachiyomi.domain.manga.interactor.GetLibraryManga
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.track.interactor.GetTracks
import tachiyomi.domain.track.model.Track
import java.net.InetSocketAddress
import java.util.concurrent.atomic.AtomicInteger

class RecommendationsAccuracyAndCacheTest {

    private interface TestAnimeSource : Source, AnimeSource

    private var server: HttpServer? = null

    @BeforeEach
    fun setUp() {
        RecommendationsRepository.clearCache()
    }

    @AfterEach
    fun tearDown() {
        server?.stop(0)
        server = null
        RecommendationsRepository.clearCache()
    }

    private fun mockTrackerManager(): TrackerManager {
        val ani = mockk<Anilist>(relaxed = true) { every { id } returns 2L }
        val mal = mockk<MyAnimeList>(relaxed = true) { every { id } returns 1L }
        val mu = mockk<MangaUpdates>(relaxed = true) { every { id } returns 7L }
        return mockk(relaxed = true) {
            every { aniList } returns ani
            every { myAnimeList } returns mal
            every { mangaUpdates } returns mu
        }
    }

    @Test
    fun `PT-BR title without English alias rejects unrelated Shoujo fuzzy hits like Fruits Basket and Mars`() = runBlocking {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = http
        http.createContext("/") { ex ->
            val path = ex.requestURI.path
            val resp = when {
                path == "/" -> """
                    {"data":{"Page":{"media":[{"title":{"romaji":"Fruits Basket","english":"Fruits Basket","native":"フルーツバスケット"},"synonyms":[],"recommendations":{"edges":[{"node":{"mediaRecommendation":{"countryOfOrigin":"JP","siteUrl":"https://anilist.co/manga/30102","title":{"romaji":"Fruits Basket Rec","english":"Mars","native":null},"synonyms":[],"coverImage":{"large":null}}}}]}}]}}}
                """.trimIndent()
                path.endsWith("/manga") -> """
                    {"data":[{"mal_id":102,"title":"Cat Street","title_english":"Cat Street","title_japanese":"キャットストリート","title_synonyms":[]}]}
                """.trimIndent()
                path.endsWith("/series/search") -> """
                    {"results":[{"hit_title":"Fruits Basket","record":{"series_id":55,"title":"Fruits Basket"}}]}
                """.trimIndent()
                path.endsWith("/series/55") -> """
                    {"recommendations":[{"series_name":"Mars","series_url":"https://mu/mars","series_image":null}],"category_recommendations":[]}
                """.trimIndent()
                else -> "{}"
            }
            val bytes = resp.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        http.start()

        val baseUrl = "http://127.0.0.1:${http.address.port}"
        val client = OkHttpClient()
        val ani = AniListRecommendationProvider(client, endpoint = "$baseUrl/")
        val mal = MyAnimeListRecommendationProvider(client, endpoint = "$baseUrl/")
        val mu = MangaUpdatesRecommendationProvider(client, endpoint = "$baseUrl/")

        val mangaPtOnly = Manga.create().copy(
            id = 500L,
            title = "Mestre Espadachim Criado Pelas Estrelas",
            description = "Um garoto pobre das favelas empunha uma espada abençoada pelas estrelas.",
        )
        val queries = RecommendationTitleMatcher.extractCandidateQueries(mangaPtOnly)
        assertEquals(listOf("Mestre Espadachim Criado Pelas Estrelas"), queries)

        assertTrue(ani.fetch(queries, RecommendationMediaKind.MANGA).isEmpty())
        assertTrue(mal.fetch(queries, RecommendationMediaKind.MANGA).isEmpty())
        val muRes = mu.fetch(queries)
        assertTrue(muRes.community.isEmpty() && muRes.similar.isEmpty())
    }

    @Test
    fun `PT-BR title with English alias in description matches Star-Embracing Swordmaster across providers`() = runBlocking {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = http
        http.createContext("/") { ex ->
            val path = ex.requestURI.path
            val body = ex.requestBody.readBytes().toString(Charsets.UTF_8)
            val resp = when {
                path == "/" && body.contains("Star-Embracing Swordmaster") -> """
                    {"data":{"Page":{"media":[{"title":{"romaji":"Byeol-eul Pum-eun Geomseong","english":"The Star-Embracing Swordmaster","native":"별을 품은 검성"},"synonyms":["Star-Embracing Swordmaster"],"recommendations":{"edges":[{"node":{"mediaRecommendation":{"countryOfOrigin":"KR","siteUrl":"https://anilist.co/manga/155555","title":{"romaji":"The Nebula's Civilization","english":"The Nebula's Civilization","native":null},"synonyms":[],"coverImage":{"large":"https://img/nebula.jpg"}}}}]}}]}}}
                """.trimIndent()
                path == "/" -> """{"data":{"Page":{"media":[]}}}"""
                path.endsWith("/series/search") && body.contains("Star-Embracing Swordmaster") -> """
                    {"results":[{"hit_title":"Star-Embracing Swordmaster","record":{"series_id":888,"title":"The Stellar Swordmaster"}}]}
                """.trimIndent()
                path.endsWith("/series/search") -> """{"results":[]}"""
                path.endsWith("/series/888") -> """
                    {"recommendations":[{"series_name":"Eternally Regressing Knight","series_url":"https://mu/erk","series_image":null}],"category_recommendations":[]}
                """.trimIndent()
                else -> "{}"
            }
            val bytes = resp.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        http.start()

        val baseUrl = "http://127.0.0.1:${http.address.port}"
        val client = OkHttpClient()
        val ani = AniListRecommendationProvider(client, endpoint = "$baseUrl/")
        val mu = MangaUpdatesRecommendationProvider(client, endpoint = "$baseUrl/")

        val mangaWithAlias = Manga.create().copy(
            id = 501L,
            title = "Mestre Espadachim Criado Pelas Estrelas",
            description = "Títulos alternativos: Star-Embracing Swordmaster / Byeol-eul Pum-eun Geomseong",
        )
        val queries = RecommendationTitleMatcher.extractCandidateQueries(mangaWithAlias)
        assertTrue(queries.contains("Star-Embracing Swordmaster"))

        val aniItems = ani.fetch(queries, RecommendationMediaKind.MANGA)
        assertEquals(listOf("The Nebula's Civilization"), aniItems.map { it.title })

        val muItems = mu.fetch(queries)
        assertEquals(listOf("Eternally Regressing Knight"), muItems.community.map { it.title })
    }

    @Test
    fun `repository streams providers progressively, isolates media kinds in library matching, and caches hits`() = runBlocking {
        val aniCalls = AtomicInteger(0)
        val muCalls = AtomicInteger(0)

        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = http
        http.createContext("/") { ex ->
            val path = ex.requestURI.path
            val resp = when {
                path == "/" -> {
                    aniCalls.incrementAndGet()
                    """
                        {"data":{"Page":{"media":[{"title":{"romaji":"Solo Leveling","english":"Solo Leveling","native":"나 혼자만 레벨업"},"synonyms":[],"recommendations":{"edges":[{"node":{"mediaRecommendation":{"countryOfOrigin":"KR","siteUrl":"https://anilist.co/manga/105398","title":{"romaji":"Omniscient Reader","english":"Omniscient Reader's Viewpoint","native":null},"synonyms":[],"coverImage":{"large":null}}}}]}}]}}}
                    """.trimIndent()
                }
                path.endsWith("/manga") -> """{"data":[{"mal_id":121496,"title":"Solo Leveling"}]}"""
                path.endsWith("/recommendations") -> """{"data":[{"entry":{"title":"Tomb Raider King","url":"https://mal/1","images":null}}]}"""
                path.endsWith("/series/search") -> {
                    muCalls.incrementAndGet()
                    Thread.sleep(150) // Simulate slower provider finishing after AniList
                    """{"results":[{"hit_title":"Solo Leveling","record":{"series_id":77,"title":"Solo Leveling"}}]}"""
                }
                path.endsWith("/series/77") -> """{"recommendations":[{"series_name":"SSS-Class Suicide Hunter","series_url":"https://mu/sss","series_image":null}],"category_recommendations":[]}"""
                else -> "{}"
            }
            val bytes = resp.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        http.start()

        val baseUrl = "http://127.0.0.1:${http.address.port}"
        val client = OkHttpClient()
        val animeSource = mockk<TestAnimeSource>(relaxed = true) { every { id } returns 11L }
        val mangaSource = mockk<Source>(relaxed = true) { every { id } returns 22L }
        val novelSource = mockk<INovelSource>(relaxed = true) { every { id } returns 33L }
        val sourceManager = mockk<SourceManager>(relaxed = true) {
            every { getOrStub(11L) } returns animeSource
            every { getOrStub(22L) } returns mangaSource
            every { getOrStub(33L) } returns novelSource
        }

        val animeEntry = LibraryManga(
            manga = Manga.create().copy(id = 901L, source = 11L, title = "Omniscient Reader's Viewpoint"),
            categories = listOf(0L), totalChapters = 10L, readCount = 0L, bookmarkCount = 0L, latestUpload = 0L, chapterFetchedAt = 0L, lastRead = 0L,
        )
        val novelEntry = LibraryManga(
            manga = Manga.create().copy(id = 902L, source = 33L, title = "Tomb Raider King"),
            categories = listOf(0L), totalChapters = 10L, readCount = 0L, bookmarkCount = 0L, latestUpload = 0L, chapterFetchedAt = 0L, lastRead = 0L,
        )
        val getLibraryManga = mockk<GetLibraryManga>(relaxed = true) {
            coEvery { await() } returns listOf(animeEntry, novelEntry)
        }
        val getTracks = mockk<GetTracks>(relaxed = true) {
            coEvery { await(any()) } returns emptyList<Track>()
        }
        val netHelper = mockk<NetworkHelper>(relaxed = true) { every { this@mockk.client } returns client }

        val repo = RecommendationsRepository(
            networkHelper = netHelper,
            trackerManager = mockTrackerManager(),
            getTracks = getTracks,
            getLibraryManga = getLibraryManga,
            sourceManager = sourceManager,
            aniList = AniListRecommendationProvider(client, endpoint = "$baseUrl/"),
            myAnimeList = MyAnimeListRecommendationProvider(client, endpoint = "$baseUrl/"),
            mangaUpdates = MangaUpdatesRecommendationProvider(client, endpoint = "$baseUrl/"),
        )

        val work = Manga.create().copy(id = 77L, source = 22L, title = "Solo Leveling", favorite = false)
        val emissions = repo.observeAll(work, RecommendationMediaKind.MANGA).toList()

        // Progressive emissions: multiple snapshots emitted as fast providers finish ahead of slower ones
        assertTrue(emissions.size >= 2, "Expected progressive streaming emissions, got ${emissions.size}")
        val finalSnapshot = emissions.last()
        val allItems = finalSnapshot.flatMap { it.items }
        assertTrue(allItems.any { it.title == "Omniscient Reader's Viewpoint" })
        // Strict media isolation: Anime and Novel library entries must NOT link as localManga for MANGA recs
        assertFalse(allItems.any { it.localManga != null })

        // Warm cache hit makes zero additional HTTP calls
        val beforeAni = aniCalls.get()
        val beforeMu = muCalls.get()
        val warm = repo.fetchAll(work, RecommendationMediaKind.MANGA)
        assertEquals(finalSnapshot, warm)
        assertEquals(beforeAni, aniCalls.get())
        assertEquals(beforeMu, muCalls.get())

        // Different media kind or linked tracker ID gets distinct cache key
        val kManga = repo.buildCacheKey(work, RecommendationMediaKind.MANGA, null, null, null)
        val kNovel = repo.buildCacheKey(work, RecommendationMediaKind.NOVEL, null, null, null)
        val kTracked = repo.buildCacheKey(work, RecommendationMediaKind.MANGA, 105398L, null, null)
        assertTrue(setOf(kManga, kNovel, kTracked).size == 3)
    }

    @Test
    fun `ToonLivre-style PT-BR title without tracker or favorite yields same-source Komikku keyword matches without unrelated Shoujo`() = runBlocking {
        val http = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0)
        server = http
        http.createContext("/") { ex ->
            val path = ex.requestURI.path
            val resp = when {
                path == "/" -> """{"data":{"Page":{"media":[]}}}"""
                path.endsWith("/manga") -> """{"data":[{"mal_id":102,"title":"Cat Street"}]}"""
                path.endsWith("/series/search") -> """{"results":[{"hit_title":"As Estrelas Cantam","record":{"series_id":22049930181,"title":"Hoshi wa Utau"}}]}"""
                path.endsWith("/series/22049930181") -> """{"recommendations":[{"series_name":"Fruits Basket","series_url":"https://mu/fb","series_image":null}],"category_recommendations":[]}"""
                else -> "{}"
            }
            val bytes = resp.toByteArray()
            ex.responseHeaders.add("Content-Type", "application/json")
            ex.sendResponseHeaders(200, bytes.size.toLong())
            ex.responseBody.use { it.write(bytes) }
        }
        http.start()

        val anchor = Manga.create().copy(
            id = 600L,
            source = 44L,
            url = "/manga/mestre-espadachim-criado-pelas-estrelas",
            title = "Mestre Espadachim Criado Pelas Estrelas",
            favorite = false,
        )
        val keywords = RecommendationTitleMatcher.extractRelatedSearchKeywords(anchor)
        assertTrue(keywords.containsAll(listOf("Espadachim", "Estrelas")))

        val mockToonLivre = mockk<CatalogueSource>(relaxed = true) {
            every { id } returns 44L
            every { name } returns "ToonLivre"
            every { getFilterList() } returns FilterList()
            coEvery { getSearchManga(1, "Espadachim", any()) } returns MangasPage(
                mangas = listOf(
                    SManga.create().apply {
                        url = anchor.url
                        title = anchor.title
                    },
                    SManga.create().apply {
                        url = "/manga/o-espadachim-de-nivel-1"
                        title = "O Espadachim de Nível 1"
                        thumbnail_url = "https://img.toon/s1.jpg"
                    },
                ),
                hasNextPage = false,
            )
            coEvery { getSearchManga(1, "Estrelas", any()) } returns MangasPage(
                mangas = listOf(
                    SManga.create().apply {
                        url = "/manga/o-espadachim-de-nivel-1"
                        title = "O Espadachim de Nível 1"
                        thumbnail_url = "https://img.toon/s1.jpg"
                    },
                    SManga.create().apply {
                        url = "/manga/cacador-das-estrelas"
                        title = "Caçador das Estrelas"
                        thumbnail_url = "https://img.toon/s2.jpg"
                    },
                ),
                hasNextPage = false,
            )
            coEvery { getSearchManga(1, "Mestre", any()) } returns MangasPage(emptyList(), false)
        }

        val sourceManager = mockk<SourceManager>(relaxed = true) {
            every { get(44L) } returns mockToonLivre
            every { getOrStub(44L) } returns mockToonLivre
        }
        val getLibraryManga = mockk<GetLibraryManga>(relaxed = true) { coEvery { await() } returns emptyList() }
        val getTracks = mockk<GetTracks>(relaxed = true) { coEvery { await(any()) } returns emptyList() }
        val client = OkHttpClient()
        val netHelper = mockk<NetworkHelper>(relaxed = true) { every { this@mockk.client } returns client }
        val baseUrl = "http://127.0.0.1:${http.address.port}"

        val repo = RecommendationsRepository(
            networkHelper = netHelper,
            trackerManager = mockTrackerManager(),
            getTracks = getTracks,
            getLibraryManga = getLibraryManga,
            sourceManager = sourceManager,
            aniList = AniListRecommendationProvider(client, endpoint = "$baseUrl/"),
            myAnimeList = MyAnimeListRecommendationProvider(client, endpoint = "$baseUrl/"),
            mangaUpdates = MangaUpdatesRecommendationProvider(client, endpoint = "$baseUrl/"),
        )

        val finalResults = repo.fetchAll(anchor, RecommendationMediaKind.MANGA)
        val sourceSection = finalResults.firstOrNull { it.providerId == RecommendationsRepository.SOURCE_RELATED_PROVIDER_ID }
        assertTrue(sourceSection != null && sourceSection.items.size == 2)
        // Candidate matched by multiple keywords ranks first and preserves sourceId + coverUrl
        assertEquals("O Espadachim de Nível 1", sourceSection!!.items.first().title)
        assertEquals(44L, sourceSection.items.first().sourceId)
        assertFalse(finalResults.flatMap { it.items }.any { it.title in setOf("Fruits Basket", "Mars", "Cat Street") })
    }
}
