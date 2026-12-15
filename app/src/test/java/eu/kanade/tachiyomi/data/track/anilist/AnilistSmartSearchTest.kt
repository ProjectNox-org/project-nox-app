package eu.kanade.tachiyomi.data.track.anilist

import eu.kanade.tachiyomi.data.track.model.TrackSearch
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class AnilistSmartSearchTest {

    @Test
    fun `extractSearchProfile parses PT-BR and EN aliases cleanly while removing noise`() {
        val description = """
            <b>Sinopse:</b> Uma nobre volta no tempo para mudar seu destino.<br><br>
            Títulos alternativos:
            • EN: The Villainess Reverses the Hourglass;
            • Romaji: Akuyaku Reijou wa Sunadokei wo Kaesu (Official) / 악녀는 모래시계를 되돌린다
            Nome alternativo: N/A, ?, Vila do Tempo
            Synopsis: Texto que não deve entrar como título.
        """.trimIndent()

        val profile = AnilistSmartSearch.extractSearchProfile(
            title = "A Vilã Reverte a Ampulheta [PT-BR]",
            description = description,
        )

        assertEquals("A Vilã Reverte a Ampulheta", profile.primaryTitle)
        assertTrue(profile.aliases.contains("The Villainess Reverses the Hourglass"))
        assertTrue(profile.aliases.contains("Akuyaku Reijou wa Sunadokei wo Kaesu"))
        assertTrue(profile.aliases.contains("악녀는 모래시계를 되돌린다"))
        assertTrue(profile.aliases.contains("Vila do Tempo"))
        assertTrue(profile.aliases.none { it.equals("N/A", ignoreCase = true) || it == "?" || it.contains("não deve entrar") })
    }

    @Test
    fun `prioritizedQueries puts English, Romaji, and Native ahead of PT-BR within limit`() {
        val description = """
            Also known as: Solo Max-Level Newbie, 俺だけレベルアップな件, O Novato de Nível Máximo
        """.trimIndent()

        val profile = AnilistSmartSearch.extractSearchProfile(
            title = "O Caçador de Nível Máximo no Mundo",
            description = description,
            maxQueries = 3,
        )

        assertEquals(3, profile.prioritizedQueries.size)
        val enIndex = profile.prioritizedQueries.indexOf("Solo Max-Level Newbie")
        val ptIndex = profile.prioritizedQueries.indexOfFirst { it.contains("Novato") || it.contains("Caçador") }
        assertTrue(enIndex in 0..1, "Expected EN/Romaji query first, got ${profile.prioritizedQueries}")
        assertTrue(ptIndex == -1 || enIndex < ptIndex, "Expected EN ahead of PT-BR, got ${profile.prioritizedQueries}")
    }

    @Test
    fun `search ranks cross-format candidates, preselects best match, updates effectiveQuery, and stops early`() = runBlocking {
        val description = """
            Alternative titles: Omniscient Reader's Viewpoint / 전지적 독자 시점
        """.trimIndent()
        val profile = AnilistSmartSearch.extractSearchProfile(
            title = "Ponto de Vista do Leitor Onisciente",
            description = description,
        )

        val queriedTerms = mutableListOf<String>()
        val irrelevant = TrackSearch.create(2L).apply {
            remote_id = 100L
            title = "Some Unrelated Story"
            publishing_type = "Manga"
        }
        val expected = TrackSearch.create(2L).apply {
            remote_id = 119257L
            title = "Omniscient Reader's Viewpoint"
            alternativeTitles = listOf("Jeonjijeok Dokja Sijeom", "전지적 독자 시점")
            publishing_type = "Manhwa"
        }

        val outcome = AnilistSmartSearch.search(
            profile = profile,
            searchByIdFn = { null },
            searchByQueryFn = { q ->
                queriedTerms += q
                if (q.contains("Omniscient", ignoreCase = true)) {
                    listOf(irrelevant, expected)
                } else {
                    emptyList()
                }
            },
        )

        assertEquals(listOf("Omniscient Reader's Viewpoint"), queriedTerms)
        assertNotNull(outcome.preselected)
        assertEquals(119257L, outcome.preselected!!.remote_id)
        assertEquals(119257L, outcome.results.first().remote_id)
        assertEquals("Omniscient Reader's Viewpoint", outcome.effectiveQuery)
    }

    @Test
    fun `search resolves explicit AniList ID first when metadata provides it`() = runBlocking {
        val profile = AnilistSmartSearch.extractSearchProfile(
            title = "Título Localizado",
            description = "Fonte original: https://anilist.co/manga/105398/Solo-Leveling/",
        )
        assertEquals(105398L, profile.anilistId)

        var textQueries = 0
        val expected = TrackSearch.create(2L).apply {
            remote_id = 105398L
            title = "Solo Leveling"
        }
        val outcome = AnilistSmartSearch.search(
            profile = profile,
            searchByIdFn = { id -> if (id == 105398L) expected else null },
            searchByQueryFn = {
                textQueries++
                emptyList()
            },
        )

        assertEquals(0, textQueries)
        assertEquals(105398L, outcome.preselected?.remote_id)
        assertEquals("Solo Leveling", outcome.effectiveQuery)
    }

    @Test
    fun `search falls back cleanly when synopsis has no alternative titles`() = runBlocking {
        val profile = AnilistSmartSearch.extractSearchProfile(
            title = "História Única Sem Aliases",
            description = "Um aventureiro explora masmorras perigosas para sobreviver.",
        )

        assertTrue(profile.aliases.isEmpty())
        assertEquals(listOf("História Única Sem Aliases"), profile.prioritizedQueries)

        val weakCandidate = TrackSearch.create(2L).apply {
            remote_id = 999L
            title = "Completely Different Comic"
        }
        val outcome = AnilistSmartSearch.search(
            profile = profile,
            searchByIdFn = { null },
            searchByQueryFn = { listOf(weakCandidate) },
        )

        assertEquals(1, outcome.results.size)
        assertNull(outcome.preselected)
        assertEquals("História Única Sem Aliases", outcome.effectiveQuery)
    }
}
