package eu.kanade.translation.translator

import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Test

class BrazilianPortugueseMachinePostEditorTest {

    @Test
    fun `converts european progressive to brazilian gerund`() {
        assertEquals(
            "Eu estou saindo agora.",
            edit(
                source = "I am leaving now.",
                translation = "Eu estou a sair agora.",
            ),
        )
    }

    @Test
    fun `replaces ficheiro and ficheiros without literal dollar placeholder`() {
        assertEquals(
            "Abra o arquivo e salve os arquivos na tela do celular!",
            edit(
                source = "Open the file and save the files on the phone screen!",
                translation = "Abra o ficheiro e salve os ficheiros no ecrã do telemóvel ！",
            ),
        )
    }

    @Test
    fun `normalizes fullwidth punctuation and spaced punctuation`() {
        assertEquals(
            "O quê?! Isso é impossível...",
            edit(
                source = "What?! That's impossible...",
                translation = "O quê ？ ！ Isso é impossível …",
            ),
        )
    }

    @Test
    fun `does not change another target language`() {
        assertEquals(
            "ficheiros?",
            postEditMachineTranslation(
                sourceText = "files?",
                translatedText = "ficheiros?",
                targetLanguage = TextTranslatorLanguage.ENGLISH,
            ),
        )
    }

    private fun edit(source: String, translation: String): String {
        return postEditMachineTranslation(
            sourceText = source,
            translatedText = translation,
            targetLanguage = TextTranslatorLanguage.PORTUGUESE,
        )
    }
}
