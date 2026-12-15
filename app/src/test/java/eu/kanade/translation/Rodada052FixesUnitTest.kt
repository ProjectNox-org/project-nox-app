package eu.kanade.translation

import eu.kanade.translation.live.LiveReaderTranslator
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.memory.TranslationMemoryEntry
import eu.kanade.translation.memory.TranslationMemoryEntryType
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.splitAtSourceFragment
import eu.kanade.translation.presentation.BalloonTextShaper
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.ConnectedBubbleSentenceLinker
import eu.kanade.translation.translator.MegaTranslator
import eu.kanade.translation.translator.SeriesProperNounProtector
import eu.kanade.translation.translator.TextTranslator
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.postEditMachineTranslation
import kotlinx.coroutines.runBlocking
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotNull
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore

class Rodada052FixesUnitTest {

    @Test
    fun `SeriesProperNounProtector protects Korean names ALL-CAPS Mr title and RPG ranks without leaking English pronouns`() {
        val texts = listOf(
            "SUNG JINWOO STEPPED INTO THE GATE.",
            "MR. SUNG IS AN E-RANK HUNTER!",
            "HE'S AN E-RANK HUNTER, AND HE SEEMS NO DIFFERENT!",
            "HOW DID HE GET INJURED THIS MANY TIMES? IT'S A MIRACLE THAT HE'S STILL ALIVE!",
            "MISS YOU! CONTACT THE HUNTER ASSOCIATION SUPPORT AND GENERAL AFFAIRS DIVISION!",
            "HE DIES OR HE GOING ANYWAY? HUNTER DUE SOON!",
            "Even an S-RANK would hesitate.",
            "NAME: Cha Hae-In",
        )
        val learned = SeriesProperNounProtector.extractRecurringNames(
            sourceTexts = texts,
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
        )
        val bySrc = learned.associateBy { it.src.lowercase() }
        assertTrue(bySrc.containsKey("sung jinwoo"), "Expected SUNG JINWOO in learned glossary: ${bySrc.keys}")
        assertEquals("Rank E", bySrc["e-rank"]?.dst)
        assertEquals("Rank S", bySrc["s-rank"]?.dst)
        assertEquals("Sr. Sung", bySrc["mr. sung"]?.dst)
        assertTrue(bySrc.containsKey("cha hae-in"), "Expected NAME field Cha Hae-In: ${bySrc.keys}")

        assertFalse(bySrc.containsKey("he"), "English pronoun 'he' must never be extracted")
        assertFalse(bySrc.containsKey("you"), "English pronoun 'you' must never be extracted")
        assertFalse(bySrc.containsKey("miss you"), "English phrase 'Miss You' must never be extracted")
        assertFalse(bySrc.containsKey("he seems"), "English phrase 'he seems' must never be extracted")
        assertFalse(bySrc.containsKey("he get"), "English phrase 'he get' must never be extracted")
        assertFalse(bySrc.containsKey("he dies"), "English phrase 'he dies' must never be extracted")
        assertFalse(bySrc.containsKey("he going"), "English phrase 'he going' must never be extracted")
        assertFalse(bySrc.containsKey("hunter due"), "English phrase 'hunter due' must never be extracted")
        assertFalse(bySrc.containsKey("association"), "English common noun 'association' must never be extracted")
        assertFalse(bySrc.containsKey("seems"), "English verb 'seems' must never be extracted")
    }

    @Test
    fun `TranslationGlossary restores dotted NOXTERM placeholders cleanly with zero raw token leak`() {
        val entries = listOf(
            TranslationMemoryEntry(
                source = "Sung Jinwoo",
                target = "Sung Jinwoo",
                type = TranslationMemoryEntryType.NAME,
                isProtected = true,
            ),
        )
        val prepared = TranslationGlossary.prepare("Sung Jinwoo", entries)
        val restored = TranslationGlossary.resolve(prepared, "N.oxterm0000zxq", entries)
        assertEquals("Sung Jinwoo", restored)
        assertFalse(restored.contains("oxterm", ignoreCase = true))

        val midSentence = TranslationGlossary.prepare("Talk to Sung Jinwoo now", entries)
        val restoredMid = TranslationGlossary.resolve(midSentence, "Fale com n.oxterm_0000·zxq agora", entries)
        assertEquals("Fale com Sung Jinwoo agora", restoredMid)
    }

    @Test
    fun `ConnectedBubbleSentenceLinker never links monitor table labels or different-case cells into dialogue`() {
        val injuryCell = TranslationBlock(
            text = "Injury C",
            x = 346f,
            y = 2690f,
            width = 75f,
            height = 41f,
            symWidth = 10.5f,
            symHeight = 39f,
            angle = -1.5f,
            balloonDetected = true,
            regionType = TranslationBlock.REGION_TYPE_DIALOGUE,
            layoutRegion = TranslationRegion(346f, 2690f, 75f, 41f),
            backgroundColor = 0xffffffff.toInt(),
        )
        val dialogue = TranslationBlock(
            text = "I DON'T BELIEVE IT. HOW DID HE GET INJURED THIS MANY TIMES?",
            x = 68f,
            y = 2845f,
            width = 270f,
            height = 133f,
            symWidth = 18.4f,
            symHeight = 28.2f,
            angle = 0f,
            balloonDetected = true,
            regionType = TranslationBlock.REGION_TYPE_DIALOGUE,
            layoutRegion = TranslationRegion(68f, 2807f, 270f, 186f),
            backgroundColor = 0xffffffff.toInt(),
        )
        ConnectedBubbleSentenceLinker.linkAdjacentSplitSentences(
            blocks = listOf(injuryCell, dialogue),
            orderComparator = TranslationBlockGrouper.resolveOrderComparator(listOf(injuryCell, dialogue), 0),
            panelBarrier = { _, _ -> true },
        )
        assertNull(injuryCell.linkedGroupId)
        assertNull(dialogue.linkedGroupId)
    }

    @Test
    fun `BrazilianPortugueseMachinePostEditor fixes profile table labels and Male Female gender`() {
        assertEquals(
            "Masculino",
            postEditMachineTranslation("Male", "Masculina", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "Feminino",
            postEditMachineTranslation("Female", "Feminina", TextTranslatorLanguage.PORTUGUESE),
        )
        assertEquals(
            "Lesão C Lesão A Lesão A Lesão B Lesão C",
            postEditMachineTranslation(
                "Injury C Injury A Injury A Injury B Injury C",
                "lesão um prejuízo uma lesão b lesão c",
                TextTranslatorLanguage.PORTUGUESE,
            ),
        )
    }

    @Test
    fun `MegaTranslator caches child translator instances across pages until close()`() = runBlocking {
        var googleCreated = 0
        var googleClosed = 0
        val prefStore = InMemoryPreferenceStore()
        val mega = MegaTranslator(
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
            strictOffline = false,
            onlineConsentGranted = true,
            cachePrefStoreProvider = { prefStore },
            isOnlineFn = { true },
            googleFactory = { from, to ->
                googleCreated++
                object : TextTranslator {
                    override val fromLang = from
                    override val toLang = to
                    override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) {
                        pages.values.forEach { p -> p.blocks.forEach { it.translation = "Olá mundo" } }
                    }
                    override fun close() { googleClosed++ }
                }
            },
            myMemoryFactory = { from, to ->
                object : TextTranslator {
                    override val fromLang = from
                    override val toLang = to
                    override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) = Unit
                    override fun close() = Unit
                }
            },
            mlKitFactory = { from, to, _ ->
                object : TextTranslator {
                    override val fromLang = from
                    override val toLang = to
                    override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) = Unit
                    override fun close() = Unit
                }
            },
        )
        val p1 = PageTranslation(mutableListOf(TranslationBlock(text = "Hello one", x = 0f, y = 0f, width = 100f, height = 40f, symWidth = 10f, symHeight = 20f, angle = 0f)), 500f, 500f)
        val p2 = PageTranslation(mutableListOf(TranslationBlock(text = "Hello two", x = 0f, y = 0f, width = 100f, height = 40f, symWidth = 10f, symHeight = 20f, angle = 0f)), 500f, 500f)

        mega.translate(mutableMapOf("p1" to p1), ComicTranslationContext("CachedReuseTest", "Ch1"))
        mega.translate(mutableMapOf("p2" to p2), ComicTranslationContext("CachedReuseTest", "Ch1"))

        assertEquals(1, googleCreated, "MegaTranslator must reuse child engines across calls")
        assertEquals(0, googleClosed, "Child engine must stay warm until close()")
        mega.close()
        assertEquals(1, googleClosed, "MegaTranslator.close() must close cached engines")
    }

    @Test
    fun `BalloonTextShaper computeVisualCenterXFraction tracks asymmetric balloon chamber`() {
        val symLeft = listOf(0.20f, 0.12f, 0.10f, 0.12f, 0.20f)
        val symRight = listOf(0.80f, 0.88f, 0.90f, 0.88f, 0.80f)
        val symCenter = BalloonTextShaper.computeVisualCenterXFraction(symLeft, symRight)
        assertTrue(symCenter in 0.48f..0.52f, "Symmetric contour should center at ~0.5, got $symCenter")

        val rightLeft = listOf(0.32f, 0.30f, 0.28f, 0.06f, 0.10f)
        val rightRight = listOf(0.92f, 0.96f, 0.94f, 0.38f, 0.34f)
        val rightCenter = BalloonTextShaper.computeVisualCenterXFraction(rightLeft, rightRight)
        assertTrue(rightCenter > 0.56f, "Right-heavy balloon chamber should shift center right (>0.56), got $rightCenter")
    }

    @Test
    fun `splitAtSourceFragment divides grouped multi-balloon block into two independent dialogue parts`() {
        val r1 = TranslationRegion(40f, 20f, 180f, 90f)
        val r2 = TranslationRegion(20f, 150f, 210f, 110f)
        val grouped = TranslationBlock(
            text = "FIRST BALLOON SECOND BALLOON",
            translation = "PRIMEIRO SEGUNDO",
            x = 20f,
            y = 20f,
            width = 210f,
            height = 240f,
            symWidth = 22f,
            symHeight = 24f,
            angle = 0f,
            balloonDetected = true,
            sourceRegions = listOf(r1, r2),
            sourceTexts = listOf("FIRST BALLOON", "SECOND BALLOON"),
            sourceCleanupRegions = listOf(r1, r2),
        )

        val split = grouped.splitAtSourceFragment(0)
        assertNotNull(split)
        assertEquals(2, split!!.size)
        assertEquals("FIRST BALLOON", split[0].text)
        assertEquals("SECOND BALLOON", split[1].text)
        assertEquals(TranslationBlock.REGION_TYPE_DIALOGUE, split[0].regionType)
        assertEquals(TranslationBlock.REGION_TYPE_DIALOGUE, split[1].regionType)
        assertEquals(40f, split[0].x)
        assertEquals(150f, split[1].y)
    }

    @Test
    fun `LiveReaderTranslator claimOrder focuses visible page first before prefetch neighbours`() {
        val order = LiveReaderTranslator.computeClaimOrder(
            focusIndex = 5,
            pageCount = 20,
            ahead = 2,
            behind = 1,
            wholeChapter = false,
            alreadySettled = setOf(0, 1, 2, 3),
        )
        assertEquals(listOf(5, 6, 7, 4), order)
    }

    @Test
    fun `clean install factory defaults enable Mega OCR Mega Translator live and auto download translation while keeping Telegram disabled`() {
        val store = InMemoryPreferenceStore()
        val trPrefs = tachiyomi.domain.translation.TranslationPreferences(store)
        val readerPrefs = eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences(store)
        val tgPrefs = tachiyomi.domain.telegram.TelegramPreferences(store)

        assertEquals(9, trPrefs.ocrEngine().get())
        assertEquals(10, trPrefs.translationEngine().get())
        assertEquals(10, trPrefs.novelTranslationEngine().get())
        assertTrue(trPrefs.liveTranslateOnline().get())
        assertTrue(trPrefs.autoTranslateAfterDownload().get())
        assertTrue(trPrefs.preRenderDownloadedTranslations().get())
        assertTrue(trPrefs.balloonContourFitting().get())
        assertTrue(trPrefs.hybridInpainting().get())
        assertTrue(trPrefs.inpainterAot().get())
        assertTrue(trPrefs.fontPerBalloonType().get())
        assertTrue(readerPrefs.showTranslations.get())
        assertFalse(tgPrefs.enableTelegramCloud.get())
        assertFalse(tgPrefs.autoSyncLocalSourceToCloud.get())
    }

    @Test
    fun `TranslationRecoveryPolicy filters scanlation pipe credits and screentone art noise without dropping real dialogue`() {
        val policy = eu.kanade.translation.model.TranslationRecoveryPolicy
        assertTrue(policy.isWatermarkOrCredit("TL|GUWU"))
        assertTrue(policy.isWatermarkOrCredit("RD|KAISER"))
        assertTrue(policy.isWatermarkOrCredit("TS NAZA"))
        assertTrue(policy.isWatermarkOrCredit("ASURASCANS.COM/EBOOKS"))
        assertTrue(policy.isWatermarkOrCredit("COLORED MANGA.COM"))
        assertTrue(policy.isWatermarkOrCredit("CREDITS:- THE FOOL"))
        assertTrue(policy.isWatermarkOrCredit("Join discord:- tjBCRE6sz8"))

        assertFalse(policy.isTranslatable(TranslationBlock(text = "003", x = 10f, y = 10f, width = 30f, height = 20f, symWidth = 10f, symHeight = 14f, angle = 0f, balloonDetected = false)))
        assertFalse(policy.isTranslatable(TranslationBlock(text = "roD0ooX3B2S", x = 10f, y = 10f, width = 80f, height = 20f, symWidth = 10f, symHeight = 14f, angle = 0f, balloonDetected = false)))
        assertFalse(policy.isTranslatable(TranslationBlock(text = "12504556司", x = 10f, y = 10f, width = 80f, height = 20f, symWidth = 10f, symHeight = 14f, angle = 0f, balloonDetected = false)))
        assertFalse(policy.isTranslatable(TranslationBlock(text = "10 lk.", x = 10f, y = 10f, width = 40f, height = 20f, symWidth = 10f, symHeight = 14f, angle = 0f, balloonDetected = false)))
        assertFalse(policy.isTranslatable(TranslationBlock(text = "vidv. いAん", x = 10f, y = 10f, width = 50f, height = 39f, symWidth = 10f, symHeight = 14f, angle = -16f, balloonDetected = true)))
        assertFalse(policy.isTranslatable(TranslationBlock(text = "LIRTRAS", x = 10f, y = 10f, width = 33f, height = 22f, symWidth = 10f, symHeight = 14f, angle = -14.9f, balloonDetected = true)))
        assertFalse(policy.isTranslatable(TranslationBlock(text = "SATV 1A IAVSA", x = 10f, y = 10f, width = 67f, height = 79f, symWidth = 10f, symHeight = 14f, angle = -11.9f, balloonDetected = true)))
        assertTrue(policy.isTranslatable(TranslationBlock(text = "STOP RIGHT THERE!", x = 10f, y = 10f, width = 180f, height = 60f, symWidth = 14f, symHeight = 20f, angle = 0f, balloonDetected = true)))
    }

    @Test
    fun `TranslatedPageRenderer skips identical non-balloon SFX and UI label re-renders`() {
        val sfx = TranslationBlock(
            text = "DORORON",
            translation = "Dororon",
            x = 10f,
            y = 10f,
            width = 50f,
            height = 40f,
            symWidth = 14f,
            symHeight = 20f,
            angle = -18f,
            balloonDetected = true,
            regionType = TranslationBlock.REGION_TYPE_SFX,
        )
        val label = TranslationBlock(
            text = "Sung Jinwoo",
            translation = "Sung Jinwoo",
            x = 10f,
            y = 10f,
            width = 120f,
            height = 35f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = false,
            regionType = TranslationBlock.REGION_TYPE_LABEL,
        )
        val dialogue = TranslationBlock(
            text = "YES, SIR!",
            translation = "Sim, senhor!",
            x = 10f,
            y = 10f,
            width = 120f,
            height = 50f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = true,
            regionType = TranslationBlock.REGION_TYPE_DIALOGUE,
        )
        val renderer = eu.kanade.translation.presentation.TranslatedPageRenderer
        assertTrue(renderer.shouldSkipIdenticalNonSpeechRender(sfx, "Dororon"))
        assertTrue(renderer.shouldSkipIdenticalNonSpeechRender(label, "Sung Jinwoo"))
        assertFalse(renderer.shouldSkipIdenticalNonSpeechRender(dialogue, "Sim, senhor!"))
    }

    @Test
    fun `MegaOcrConsensus preserves all constituent primary lines when secondary spans full multi-line balloon`() {
        val consensus = eu.kanade.translation.recognizer.MegaOcrConsensus
        val primary = listOf(
            eu.kanade.translation.recognizer.OcrTextBlock("HE'S AN E-RANK", x = 165f, y = 1540f, width = 227f, height = 27f, symbolWidth = 14f, symbolHeight = 20f, angle = 0f, confidence = 0.90f, sourceEngine = "paddle_v6"),
            eu.kanade.translation.recognizer.OcrTextBlock("HUNTER, AND HIS", x = 160f, y = 1574f, width = 236f, height = 27f, symbolWidth = 14f, symbolHeight = 20f, angle = 0f, confidence = 0.92f, sourceEngine = "paddle_v6"),
            eu.kanade.translation.recognizer.OcrTextBlock("MANA LEVELS", x = 182f, y = 1609f, width = 193f, height = 28f, symbolWidth = 14f, symbolHeight = 20f, angle = 0f, confidence = 0.91f, sourceEngine = "paddle_v6"),
            eu.kanade.translation.recognizer.OcrTextBlock("ARE THE LOWEST", x = 156f, y = 1644f, width = 245f, height = 27f, symbolWidth = 14f, symbolHeight = 20f, angle = 0f, confidence = 0.92f, sourceEngine = "paddle_v6"),
            eu.kanade.translation.recognizer.OcrTextBlock("POSSIBLE.", x = 204f, y = 1679f, width = 148f, height = 27f, symbolWidth = 14f, symbolHeight = 20f, angle = 0f, confidence = 0.90f, sourceEngine = "paddle_v6"),
        )
        val secondary = listOf(
            eu.kanade.translation.recognizer.OcrTextBlock(
                "HE'S ANE-RANK HUNTER, AND HIS MANA LEVELS ARE THE LOWEST POSSIBLE.",
                x = 159f, y = 1539f, width = 238f, height = 165f, symbolWidth = 14f, symbolHeight = 20f, angle = 0f, confidence = 0.82f, sourceEngine = "mlkit",
            ),
        )
        val merged = consensus.mergeConsensusBlocks(primary, secondary, TextRecognizerLanguage.ENGLISH)
        assertEquals(5, merged.size, "Expected all 5 constituent Paddle lines kept without dropping line 1: ${merged.map { it.text }}")
        assertTrue(merged.any { it.text == "HE'S AN E-RANK" })
    }

    @Test
    fun `TranslationBlockGrouper keeps detached diagonal double-balloon lobes separate even on trailing comma`() {
        val upperLobe = TranslationBlock(
            text = "MY KID,",
            translation = "",
            x = 272f,
            y = 1430f,
            width = 110f,
            height = 36f,
            symWidth = 14f,
            symHeight = 22f,
            angle = 0f,
            balloonDetected = true,
            layoutRegion = eu.kanade.translation.model.TranslationRegion(216f, 1355f, 220f, 191f),
        )
        val lowerLobe = TranslationBlock(
            text = "CAN YOU PLEASE STOP STARING SO MUCH?",
            translation = "",
            x = 112f,
            y = 1585f,
            width = 165f,
            height = 74f,
            symWidth = 14f,
            symHeight = 22f,
            angle = 0f,
            balloonDetected = true,
            layoutRegion = eu.kanade.translation.model.TranslationRegion(93f, 1558f, 203f, 155f),
        )
        val grouped = eu.kanade.translation.model.TranslationBlockGrouper.group(
            listOf(upperLobe, lowerLobe),
            strict = true,
        )
        assertEquals(2, grouped.size, "Detached diagonal double-balloon lobes must remain separate: ${grouped.map { it.text }}")
    }
}
