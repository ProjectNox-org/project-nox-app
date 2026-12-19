package eu.kanade.tachiyomi.data.telegram

import eu.kanade.tachiyomi.source.model.SManga
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class TelegramTopicMetadataAndScopeTest {

    @Test
    fun `parseTopicPresentation extracts real -1002084353799 emoji bullet metadata accurately`() {
        val rawOpeningPost = """
            📌• Manhwa: O Psicopata do Murim
            🎴• Gênero: Ação/Aventura/Artes Marciais/Drama/Magia/Sobrenatural/Shounen/Lycan Toon
            📅• Lançamento: 2025
            🎙️• Idioma: Português Pt-Br
            ⚙️• Status: Atualizando
            📑• Capítulos: 07
            🗒️• Sinopse: Após morrer traído pelo próprio clã, Hyuk Jin acorda dez anos antes do massacre e decide destruir cada seita corrupta do Murim.
            ═══════════════
            #Murim #Acao #Manhwa #Renascido
        """.trimIndent()

        val meta = TelegramDocumentClassifier.parseTopicPresentation(
            messageTexts = listOf(rawOpeningPost),
            fallbackTopicTitle = "O Psicopata do Murim",
        )

        assertEquals("O Psicopata do Murim", meta.title)
        assertEquals("MANGA", meta.mediaType)
        assertEquals(2025, meta.year)
        assertEquals("Português Pt-Br", meta.language)
        assertEquals(SManga.ONGOING, meta.status)
        assertEquals(7, meta.expectedChapters)
        assertTrue(meta.description.contains("Hyuk Jin acorda dez anos antes"))
        assertFalse(meta.description.contains("═══"))
        assertFalse(meta.description.contains("#Murim"))
        assertTrue(meta.genres.containsAll(listOf("Ação", "Aventura", "Artes Marciais", "Drama", "Magia", "Sobrenatural", "Shounen", "Lycan Toon")))
        assertTrue(meta.genres.contains("Murim"))
        assertTrue(meta.genres.contains("Renascido"))
        assertEquals(MetadataOrigin.TOPIC_MESSAGE, meta.origin)
    }

    @Test
    fun `parseTopicPresentation handles light novel emoji key and multi-line synopsis`() {
        val novelPost = """
            📖• Light Novel: Caidinho pela Vilã
            • Autor: Yoo Han
            🏷️• Gêneros: Romance, Fantasia, Isekai
            📝• Sinopse:
            Primeira linha da sinopse detalhada sobre a heroína reencarnada.
            Segunda linha explicando a trama no palácio imperial.
            ---
            🔗 https://t.me/exemplo/16580
        """.trimIndent()

        val meta = TelegramDocumentClassifier.parseTopicPresentation(
            messageTexts = listOf(novelPost),
            fallbackTopicTitle = "Topic #16580",
        )

        assertEquals("Caidinho pela Vilã", meta.title)
        assertEquals("NOVEL", meta.mediaType)
        assertEquals("Yoo Han", meta.author)
        assertEquals(listOf("Romance", "Fantasia", "Isekai"), meta.genres)
        assertTrue(meta.description.contains("Primeira linha da sinopse"))
        assertTrue(meta.description.contains("Segunda linha explicando"))
        assertFalse(meta.description.contains("https://t.me"))
    }

    @Test
    fun `parseMenuCoverLink parses topic id and cleans title from Menu posts`() {
        val sampleMenuCaption = "📌• O Psicopata do Murim\nhttps://t.me/LeitoresSuperiores/17462"
        val parsed = TelegramDocumentClassifier.parseMenuCoverLink(sampleMenuCaption)
        assertNotNull(parsed)
        assertEquals(17462, parsed!!.first)
        assertEquals("O Psicopata do Murim", parsed.second)

        val internalLinkCaption = "Survival Of The Sword King\nhttps://t.me/c/2084353799/16367?single"
        val parsedInternal = TelegramDocumentClassifier.parseMenuCoverLink(internalLinkCaption)
        assertNotNull(parsedInternal)
        assertEquals(16367, parsedInternal!!.first)
        assertEquals("Survival Of The Sword King", parsedInternal.second)

        assertNull(TelegramDocumentClassifier.parseMenuCoverLink("Regras do grupo https://t.me/LeitoresSuperiores/1"))
    }

    @Test
    fun `default forum import scope resolves to FULL_GROUP_TOPICS unless explicit single topic specified`() {
        assertEquals(
            TelegramImportScope.FULL_GROUP_TOPICS,
            TelegramExtensionManager.resolveDefaultForumScope(hasExplicitTopicId = false),
        )
        assertEquals(
            TelegramImportScope.SINGLE_TOPIC,
            TelegramExtensionManager.resolveDefaultForumScope(hasExplicitTopicId = true),
        )
    }

    @Test
    fun `parseTopicPresentation tolerates missing synopsis and missing tags gracefully`() {
        val sparsePost = """
            📌• Manhwa: Obra Sem Sinopse
            ⚙️• Status: Em andamento
        """.trimIndent()
        val meta = TelegramDocumentClassifier.parseTopicPresentation(
            messageTexts = listOf(sparsePost),
            fallbackTopicTitle = "Obra Sem Sinopse",
        )
        assertEquals("Obra Sem Sinopse", meta.title)
        assertEquals(SManga.ONGOING, meta.status)
        assertTrue(meta.genres.isEmpty())
        assertEquals("", meta.description)
    }
}
