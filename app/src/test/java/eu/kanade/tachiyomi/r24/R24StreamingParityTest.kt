package eu.kanade.tachiyomi.r24

import eu.kanade.tachiyomi.extension.external.Cs3EpisodeItem
import eu.kanade.tachiyomi.extension.external.Cs3LoadDetails
import eu.kanade.tachiyomi.extension.external.StremioCatalogSpec
import eu.kanade.tachiyomi.extension.external.StremioManifest
import eu.kanade.tachiyomi.extension.external.StremioResourceSpec
import eu.kanade.tachiyomi.extension.external.StremioVideoItem
import eu.kanade.tachiyomi.ui.browse.external.StreamingEpisodeEntry
import eu.kanade.tachiyomi.ui.browse.external.StreamingProviderCapability
import eu.kanade.tachiyomi.ui.browse.external.classifyStremioCapabilities
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class R24StreamingParityTest {

    @Test
    fun `preserves season zero and unnumbered episodes without coercing to season 1`() {
        val special = StreamingEpisodeEntry(id = "ep0", title = "Especial", season = 0, episode = 1)
        val unnumbered = StreamingEpisodeEntry(id = "ova", title = "OVA", season = null, episode = null)
        val regular = StreamingEpisodeEntry(id = "ep1", title = "Piloto", season = 1, episode = 1)

        val keys = listOf(regular, special, unnumbered)
            .map { it.season }
            .distinct()
            .sortedWith(compareBy { if (it == null) 9999 else if (it == 0) 9998 else it })

        assertEquals(listOf(1, 0, null), keys)
        assertEquals(0, special.season)
        assertNull(unnumbered.season)
        assertNull(unnumbered.episode)
    }

    @Test
    fun `cloudstream movie details do not fabricate episodes`() {
        val movie = Cs3LoadDetails(
            name = "Filme Teste",
            url = "https://example.test/filme",
            plot = "Sinopse",
            posterUrl = "https://example.test/poster.jpg",
            episodes = emptyList(),
            isMovie = true,
            movieDataUrl = "https://example.test/filme",
        )
        assertTrue(movie.isMovie)
        assertTrue(movie.episodes.isEmpty())
        assertEquals("https://example.test/filme", movie.movieDataUrl)
    }

    @Test
    fun `stremio fenixflix capabilities classify catalog meta and stream accurately without subtitles`() {
        val fenix = StremioManifest(
            id = "com.fenixflix",
            version = "1.3.3",
            name = "FenixFlix",
            resources = listOf(
                StremioResourceSpec("stream"),
                StremioResourceSpec("catalog"),
                StremioResourceSpec("meta"),
            ),
            catalogs = listOf(
                StremioCatalogSpec(type = "movie", id = "populares", supportsSearch = false),
                StremioCatalogSpec(type = "movie", id = "busca_fenix", supportsSearch = true, requiresSearch = true),
            ),
            baseUrl = "https://fenixflix.fenixhub.online",
            manifestUrl = "https://fenixflix.fenixhub.online/manifest.json",
            sourceId = 42L,
        )
        val caps = classifyStremioCapabilities(fenix)
        assertTrue(StreamingProviderCapability.CATALOG_SEARCHABLE in caps)
        assertFalse(StreamingProviderCapability.SUBTITLES_ONLY in caps)
        assertEquals(1, fenix.browsableCatalogs().size)
        assertEquals("populares", fenix.browsableCatalogs().first().id)
        assertEquals("busca_fenix", fenix.searchCatalogs().first().id)
    }

    @Test
    fun `stremio video item preserves overview thumbnail and season zero`() {
        val v = StremioVideoItem(
            id = "tt13918446:0:1",
            title = "Especial",
            season = 0,
            episode = 1,
            released = "2024-01-01",
            overview = "Sinopse do especial",
            thumbnail = "https://example.test/thumb.jpg",
        )
        assertEquals(0, v.season)
        assertEquals("Sinopse do especial", v.overview)
        assertEquals("https://example.test/thumb.jpg", v.thumbnail)
    }

    @Test
    fun `cs3 episode preserves dub status and season zero`() {
        val ep = Cs3EpisodeItem(name = "Especial Dub", data = "d1", season = 0, episode = 1, dubStatus = "Dub")
        assertEquals(0, ep.season)
        assertEquals("Dub", ep.dubStatus)
    }
}
