package eu.kanade.translation

import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.MegaTranslator
import eu.kanade.translation.translator.MegaTranslatorConsensus
import eu.kanade.translation.translator.TextTranslator
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.PreferenceStore

class MegaTranslatorTest {

    private fun block(text: String) = TranslationBlock(
        text = text,
        width = 160f,
        height = 60f,
        x = 20f,
        y = 20f,
        symHeight = 16f,
        symWidth = 10f,
        angle = 0f,
    )

    @Test
    fun `mega translator is default recommended ordinal 10 and keeps offline property`() {
        assertEquals(10, TextTranslators.MEGA.ordinal)
        assertTrue(TextTranslators.MLKIT.isLocalOffline)
        assertFalse(TextTranslators.GOOGLE.isLocalOffline)
        assertFalse(TextTranslators.MEGA.isLocalOffline)
    }

    @Test
    fun `already in target language detects matching English and Arabic scripts`() {
        assertTrue(
            MegaTranslatorConsensus.isAlreadyInTargetLanguage(
                "Wait a second!",
                TextRecognizerLanguage.ENGLISH,
                TextTranslatorLanguage.ENGLISH,
            ),
        )
        assertTrue(
            MegaTranslatorConsensus.isAlreadyInTargetLanguage(
                "مرحبا كيف حالك اليوم؟",
                TextRecognizerLanguage.ENGLISH,
                TextTranslatorLanguage.ARABIC,
            ),
        )
        assertFalse(
            MegaTranslatorConsensus.isAlreadyInTargetLanguage(
                "What are you doing here?",
                TextRecognizerLanguage.ENGLISH,
                TextTranslatorLanguage.ARABIC,
            ),
        )
    }

    @Test
    fun `consensus picks accurate pt-BR and Arabic RTL translations preserving numbers and negations`() {
        val ptResult = MegaTranslatorConsensus.selectBestCandidate(
            sourceText = "Do NOT lose those 300 coins!",
            candidates = listOf(
                MegaTranslatorConsensus.EngineCandidate("broken_a", "Perca essas moedas"),
                MegaTranslatorConsensus.EngineCandidate("google_pt", "NÃO perca essas 300 moedas!"),
                MegaTranslatorConsensus.EngineCandidate("echo_fail", "Do NOT lose those 300 coins!"),
            ),
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
        )
        assertEquals("google_pt", ptResult.winnerEngine)
        assertTrue(ptResult.text.contains("300"))

        val arResult = MegaTranslatorConsensus.selectBestCandidate(
            sourceText = "Do NOT open door 7!",
            candidates = listOf(
                MegaTranslatorConsensus.EngineCandidate("untranslated", "Do NOT open door 7!"),
                MegaTranslatorConsensus.EngineCandidate("google_ar", "لا تفتح الباب رقم 7!"),
                MegaTranslatorConsensus.EngineCandidate("truncated_drop", "افتح"),
            ),
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.ARABIC,
        )
        assertEquals("google_ar", arResult.winnerEngine)
        assertTrue(arResult.text.contains("لا"))
        assertTrue(arResult.text.contains("7"))
    }

    @Test
    fun `strict offline and missing online consent never invoke Google or MyMemory`() = runTest {
        var onlineCalled = 0
        var offlineCalled = 0
        val prefStore = mockk<PreferenceStore>(relaxed = true)
        every { prefStore.getString(any(), any()) } answers {
            mockk(relaxed = true) { every { get() } returns "" }
        }
        every { prefStore.getStringSet(any(), any()) } answers {
            mockk(relaxed = true) { every { get() } returns emptySet() }
        }
        every { prefStore.getInt(any(), any()) } answers {
            mockk(relaxed = true) { every { get() } returns 0 }
        }
        every { prefStore.getLong(any(), any()) } answers {
            mockk(relaxed = true) { every { get() } returns 0L }
        }
        every { prefStore.getBoolean(any(), any()) } answers {
            mockk(relaxed = true) { every { get() } returns false }
        }

        val fakeOnline = object : TextTranslator {
            override val fromLang = TextRecognizerLanguage.ENGLISH
            override val toLang = TextTranslatorLanguage.PORTUGUESE
            override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) {
                onlineCalled++
            }
            override fun close() = Unit
        }
        val fakeMlKit = object : TextTranslator {
            override val fromLang = TextRecognizerLanguage.ENGLISH
            override val toLang = TextTranslatorLanguage.PORTUGUESE
            override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) {
                offlineCalled++
                pages.values.flatMap { it.blocks }.forEach { it.translation = "Tradução local" }
            }
            override fun close() = Unit
        }

        val strictEngine = MegaTranslator(
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
            strictOffline = true,
            onlineConsentGranted = true,
            cachePrefStoreProvider = { prefStore },
            isOnlineFn = { true },
            googleFactory = { _, _ -> fakeOnline },
            myMemoryFactory = { _, _ -> fakeOnline },
            mlKitFactory = { _, _, _ -> fakeMlKit },
        )
        val p1 = mutableMapOf("1.jpg" to PageTranslation(mutableListOf(block("Run away!")), 800f, 1200f))
        strictEngine.translate(p1, ComicTranslationContext("Test Series", "Ch 1"))
        assertEquals(0, onlineCalled)
        assertEquals(1, offlineCalled)
        assertEquals("Tradução local!", p1["1.jpg"]!!.blocks.single().translation)

        val unconsentedEngine = MegaTranslator(
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
            strictOffline = false,
            onlineConsentGranted = false,
            cachePrefStoreProvider = { prefStore },
            isOnlineFn = { true },
            googleFactory = { _, _ -> fakeOnline },
            myMemoryFactory = { _, _ -> fakeOnline },
            mlKitFactory = { _, _, _ -> fakeMlKit },
        )
        val p2 = mutableMapOf("2.jpg" to PageTranslation(mutableListOf(block("Look out!")), 800f, 1200f))
        unconsentedEngine.translate(p2, ComicTranslationContext("Test Series", "Ch 2"))
        assertEquals(0, onlineCalled)
        assertEquals(2, offlineCalled)
    }

    @Test
    fun `online ensemble preserves multi-page structure and rescues dropped negation without cache poisoning`() = runTest {
        val prefStore = tachiyomi.core.common.preference.InMemoryPreferenceStore()
        val seenPageCounts = mutableListOf<Int>()
        val fakeGoogle = object : TextTranslator {
            override val fromLang = TextRecognizerLanguage.ENGLISH
            override val toLang = TextTranslatorLanguage.PORTUGUESE
            override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) {
                seenPageCounts += pages.size
                val blocks = pages.values.flatMap { it.blocks }
                // Simulate broken Google output dropping negation on block 0 while succeeding on block 1
                if (blocks.isNotEmpty()) blocks[0].translation = "Abra essa porta 7!"
                if (blocks.size > 1) blocks[1].translation = "Nós vamos avançar."
            }
            override fun close() = Unit
        }
        val escalatedSeen = mutableListOf<String>()
        val fakeMyMemory = object : TextTranslator {
            override val fromLang = TextRecognizerLanguage.ENGLISH
            override val toLang = TextTranslatorLanguage.PORTUGUESE
            override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) {
                pages.values.flatMap { it.blocks }.forEach { b ->
                    escalatedSeen += b.text
                    b.translation = "NÃO abra essa porta 7!"
                }
            }
            override fun close() = Unit
        }
        val fakeMlKit = object : TextTranslator {
            override val fromLang = TextRecognizerLanguage.ENGLISH
            override val toLang = TextTranslatorLanguage.PORTUGUESE
            override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) = Unit
            override fun close() = Unit
        }

        val mega = MegaTranslator(
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
            strictOffline = false,
            onlineConsentGranted = true,
            cachePrefStoreProvider = { prefStore },
            isOnlineFn = { true },
            googleFactory = { _, _ -> fakeGoogle },
            myMemoryFactory = { _, _ -> fakeMyMemory },
            mlKitFactory = { _, _, _ -> fakeMlKit },
        )
        val pages = linkedMapOf(
            "01.jpg" to PageTranslation(mutableListOf(block("Do NOT open door 7!")), 800f, 1200f),
            "02.jpg" to PageTranslation(mutableListOf(block("We will move forward.")), 800f, 1200f),
        )
        mega.translate(pages, ComicTranslationContext("Tower Guard", "Ch 5"))

        assertEquals(listOf(2), seenPageCounts, "MegaTranslator must preserve real multi-page map rather than flattening into 1 batch page")
        assertEquals(listOf("Do NOT open door 7!"), escalatedSeen)
        assertEquals("NÃO abra essa porta 7!", pages["01.jpg"]!!.blocks.single().translation)
        assertEquals("Nós vamos avançar.", pages["02.jpg"]!!.blocks.single().translation)
    }

    @Test
    fun `shouldEscalateForVerification does not treat non-English Latin Cyrillic or Arabic as CJK`() {
        val nonCjkSamples = listOf(
            Triple(TextRecognizerLanguage.SPANISH, "¡Vamos allá!", "Vamos lá!"),
            Triple(TextRecognizerLanguage.FRENCH, "Attends-moi!", "Espera por mim!"),
            Triple(TextRecognizerLanguage.GERMAN, "Warte mal!", "Espera aí!"),
            Triple(TextRecognizerLanguage.ITALIAN, "Andiamo via!", "Vamos embora!"),
            Triple(TextRecognizerLanguage.PORTUGUESE, "Vamos embora!", "Let's go!"),
            Triple(TextRecognizerLanguage.RUSSIAN, "Подожди!", "Espera!"),
            Triple(TextRecognizerLanguage.ARABIC, "انتظر!", "Espera!"),
        )
        nonCjkSamples.forEach { (lang, src, cand) ->
            val target = if (lang == TextRecognizerLanguage.PORTUGUESE) TextTranslatorLanguage.ENGLISH else TextTranslatorLanguage.PORTUGUESE
            val escalated = MegaTranslatorConsensus.shouldEscalateForVerification(src, cand, lang, target)
            assertFalse(escalated, "Clean short $lang bubble '$src' must not escalate as CJK")
        }
        assertTrue(
            MegaTranslatorConsensus.shouldEscalateForVerification(
                "待ってくれ",
                "Espera",
                TextRecognizerLanguage.JAPANESE,
                TextTranslatorLanguage.PORTUGUESE,
            ),
            "Short Japanese bubble should still escalate for verification",
        )
    }

    @Test
    fun `online escalation skips ML Kit when language models are not downloaded`() = runTest {
        val prefStore = tachiyomi.core.common.preference.InMemoryPreferenceStore()
        var mlKitCalled = false
        val fakeGoogle = object : TextTranslator {
            override val fromLang = TextRecognizerLanguage.ENGLISH
            override val toLang = TextTranslatorLanguage.PORTUGUESE
            override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) {
                pages.values.flatMap { it.blocks }.forEach { it.translation = "Abra a porta." } // drops negation -> triggers escalation
            }
            override fun close() = Unit
        }
        val fakeMyMemory = object : TextTranslator {
            override val fromLang = TextRecognizerLanguage.ENGLISH
            override val toLang = TextTranslatorLanguage.PORTUGUESE
            override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) {
                pages.values.flatMap { it.blocks }.forEach { it.translation = "Não abra a porta." }
            }
            override fun close() = Unit
        }
        val fakeMlKit = object : TextTranslator {
            override val fromLang = TextRecognizerLanguage.ENGLISH
            override val toLang = TextTranslatorLanguage.PORTUGUESE
            override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) {
                mlKitCalled = true
            }
            override fun close() = Unit
        }

        val mega = MegaTranslator(
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
            strictOffline = false,
            onlineConsentGranted = true,
            cachePrefStoreProvider = { prefStore },
            isOnlineFn = { true },
            googleFactory = { _, _ -> fakeGoogle },
            myMemoryFactory = { _, _ -> fakeMyMemory },
            mlKitFactory = { _, _, _ -> fakeMlKit },
            mlKitDownloadedCheck = { _, _ -> false },
        )
        val pages = linkedMapOf(
            "01.jpg" to PageTranslation(mutableListOf(block("Do NOT open the door.")), 800f, 1200f),
        )
        mega.translate(pages, ComicTranslationContext("NoDownloadGuard", "Ch 1"))
        assertFalse(mlKitCalled, "Online escalation must skip ML Kit when models are not downloaded")
        assertEquals("Não abra a porta.", pages["01.jpg"]!!.blocks.single().translation)
    }
}
