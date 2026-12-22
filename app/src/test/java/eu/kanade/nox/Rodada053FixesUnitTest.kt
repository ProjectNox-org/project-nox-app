package eu.kanade.nox

import android.graphics.Bitmap
import android.graphics.Color
import eu.kanade.tachiyomi.animesource.online.AnimeHttpSource
import eu.kanade.tachiyomi.data.discord.DiscordAppScreen
import eu.kanade.tachiyomi.data.discord.DiscordCoverFraming
import eu.kanade.tachiyomi.data.discord.DiscordCoverMode
import eu.kanade.tachiyomi.data.discord.DiscordRichPresenceManager
import eu.kanade.tachiyomi.data.telegram.CloudChapter
import eu.kanade.tachiyomi.data.telegram.CloudManga
import eu.kanade.tachiyomi.data.telegram.LocalSyncedHashRecord
import eu.kanade.tachiyomi.data.telegram.TelegramCloudManager
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.memory.TranslationMemoryEntry
import eu.kanade.translation.memory.TranslationMemoryEntryType
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.presentation.BalloonTextShaper
import eu.kanade.translation.recognizer.MegaOcrConsensus
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.PanelBarrierDetector
import eu.kanade.translation.recognizer.SpeechBubbleAnalyzer
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkStatic
import io.mockk.unmockkStatic
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.GROQ_CHAT_COMPLETIONS_URL
import eu.kanade.translation.translator.MegaTranslator
import eu.kanade.translation.translator.SeriesProperNounProtector
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationRefusalDetector
import eu.kanade.translation.translator.XAI_GROK_CHAT_COMPLETIONS_URL
import eu.kanade.translation.translator.formatComicTranslationRequest
import eu.kanade.translation.translator.postEditMachineTranslation
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import tachiyomi.core.common.preference.InMemoryPreferenceStore
import eu.kanade.translation.model.splitAtSourceFragment
import org.junit.jupiter.api.Assertions.assertNotNull
import tachiyomi.core.common.preference.Preference
import eu.kanade.translation.model.splitAtSourceFragment
import org.junit.jupiter.api.Assertions.assertNotNull
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.discord.DiscordPreferences
import tachiyomi.domain.telegram.TelegramPreferences
import tachiyomi.domain.translation.TranslationLlmProvider
import tachiyomi.domain.translation.TranslationPreferences
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.concurrent.ConcurrentHashMap

class Rodada053FixesUnitTest {

    private fun resolveFontDir(): File {
        val candidates = listOf(
            File("src/main/res/font"),
            File("app/src/main/res/font"),
        )
        return candidates.firstOrNull { it.isDirectory }
            ?: error("Could not locate app/src/main/res/font from ${File(".").absolutePath}")
    }

    /**
     * Pure binary TTF/OTF `cmap` Unicode coverage checker (Format 4 & Format 12 subtables).
     */
    private fun ttfSupportsCodePoint(bytes: ByteArray, cp: Int): Boolean {
        val buf = ByteBuffer.wrap(bytes).order(ByteOrder.BIG_ENDIAN)
        val numTables = buf.getShort(4).toInt() and 0xFFFF
        var cmapOffset = -1
        for (i in 0 until numTables) {
            val recOff = 12 + i * 16
            val tag = String(bytes, recOff, 4, Charsets.US_ASCII)
            if (tag == "cmap") {
                cmapOffset = buf.getInt(recOff + 8)
                break
            }
        }
        if (cmapOffset < 0) return false
        val numSub = buf.getShort(cmapOffset + 2).toInt() and 0xFFFF
        for (i in 0 until numSub) {
            val subOff = cmapOffset + buf.getInt(cmapOffset + 4 + i * 8 + 4)
            val format = buf.getShort(subOff).toInt() and 0xFFFF
            if (format == 4 && cp <= 0xFFFF) {
                val segCount = (buf.getShort(subOff + 6).toInt() and 0xFFFF) / 2
                val endCodesOff = subOff + 14
                val startCodesOff = endCodesOff + 2 * segCount + 2
                val idDeltaOff = startCodesOff + 2 * segCount
                val idRangeOff = idDeltaOff + 2 * segCount
                for (s in 0 until segCount) {
                    val endCode = buf.getShort(endCodesOff + s * 2).toInt() and 0xFFFF
                    val startCode = buf.getShort(startCodesOff + s * 2).toInt() and 0xFFFF
                    if (cp in startCode..endCode) {
                        if (startCode == 0xFFFF && endCode == 0xFFFF) break
                        val rangeOffset = buf.getShort(idRangeOff + s * 2).toInt() and 0xFFFF
                        val glyphId = if (rangeOffset == 0) {
                            (cp + buf.getShort(idDeltaOff + s * 2).toInt()) and 0xFFFF
                        } else {
                            val idxOff = idRangeOff + s * 2 + rangeOffset + (cp - startCode) * 2
                            val rawGlyph = buf.getShort(idxOff).toInt() and 0xFFFF
                            if (rawGlyph == 0) 0 else (rawGlyph + buf.getShort(idDeltaOff + s * 2).toInt()) and 0xFFFF
                        }
                        if (glyphId != 0) return true
                    }
                }
            } else if (format == 12) {
                val nGroups = buf.getInt(subOff + 12)
                for (g in 0 until nGroups) {
                    val gOff = subOff + 16 + g * 12
                    val startChar = buf.getInt(gOff).toLong() and 0xFFFFFFFFL
                    val endChar = buf.getInt(gOff + 4).toLong() and 0xFFFFFFFFL
                    if (cp.toLong() in startChar..endChar) return true
                }
            }
        }
        return false
    }

    @Test
    fun `ponto 3 bundled PT-BR comic fonts support every PT-BR glyph and animeace is removed`() {
        val fontDir = resolveFontDir()
        assertFalse(File(fontDir, "animeace.ttf").exists(), "animeace.ttf (missing Ç/ç/—) must be deleted")

        val ptBrRequired = "ÇçÃãÕõÁáÉéÊêÍíÓóÔôÚúÂâÀà—…?!\"'~"
        val bundledComicFonts = listOf(
            "bubble_sans.otf",
            "manga_master_bb.ttf",
            "comic_neue_bold.ttf",
            "comic_neue_bold_italic.ttf",
            "patrick_hand.ttf",
            "bangers.ttf",
            "comic_spice.ttf",
            "balsamiq_sans.ttf",
        )
        for (fontName in bundledComicFonts) {
            val file = File(fontDir, fontName)
            assertTrue(file.isFile, "Missing bundled OFL font $fontName")
            val bytes = file.readBytes()
            val missing = ptBrRequired.filter { ch -> !ttfSupportsCodePoint(bytes, ch.code) }
            assertEquals("", missing, "Font $fontName is missing PT-BR glyphs: '$missing'")
        }
        assertEquals(TranslationFont.BUBBLE_SANS, TranslationFont.DEFAULT)
    }

    @Test
    fun `ponto 2 keeps short speech and stylized lines while filtering pure SFX`() {
        assertFalse(SpeechBubbleAnalyzer.isTrueLexicalSfx("YES."))
        assertFalse(SpeechBubbleAnalyzer.isTrueLexicalSfx("LET'S GO!!"))
        assertFalse(SpeechBubbleAnalyzer.isTrueLexicalSfx("LET'S GET CRACKIN'!!"))
        assertFalse(SpeechBubbleAnalyzer.isTrueLexicalSfx("SHUT UP!"))
        assertFalse(SpeechBubbleAnalyzer.isTrueLexicalSfx("BRING IT ON!"))
        assertFalse(SpeechBubbleAnalyzer.isTrueLexicalSfx("COME!"))

        assertTrue(SpeechBubbleAnalyzer.isTrueLexicalSfx("BOOM"))
        assertTrue(SpeechBubbleAnalyzer.isTrueLexicalSfx("CRASH!"))
        assertTrue(SpeechBubbleAnalyzer.isTrueLexicalSfx("SWOOSH"))
    }

    @Test
    fun `ponto 2 consensus deduplication removes exact and suffix stacked duplicates`() {
        val primary = listOf(
            OcrTextBlock(
                text = "COULD THIS BE THE END?!",
                x = 120f,
                y = 200f,
                width = 240f,
                height = 110f,
                symbolWidth = 18f,
                symbolHeight = 22f,
                angle = 0f,
                confidence = 0.88f,
                sourceEngine = "paddle_v6",
            ),
            OcrTextBlock(
                text = "THE END?!",
                x = 150f,
                y = 250f,
                width = 180f,
                height = 55f,
                symbolWidth = 18f,
                symbolHeight = 22f,
                angle = 0f,
                confidence = 0.72f,
                sourceEngine = "mlkit",
            ),
        )
        val merged = MegaOcrConsensus.mergeConsensusBlocks(primary, emptyList(), TextRecognizerLanguage.ENGLISH)
        assertEquals(1, merged.size, "Overlapping suffix duplicate must collapse to a single block: $merged")
        assertTrue(merged[0].text.contains("COULD THIS BE THE END"))
    }

    @Test
    fun `ponto 2 fixes proper noun casing ellipsis tilde LATE context and visual centroid`() {
        val lateBlocks = listOf(
            TranslationBlock(text = "YOU FINALLY ARRIVED.", x = 0f, y = 0f, width = 100f, height = 50f, symWidth = 14f, symHeight = 18f, angle = 0f).apply {
                translation = "VOCÊ FINALMENTE CHEGOU."
            },
            TranslationBlock(text = "LATE.", x = 0f, y = 80f, width = 80f, height = 40f, symWidth = 14f, symHeight = 18f, angle = 0f).apply {
                translation = "TARDE."
            },
        )
        MegaTranslator.disambiguateBareLateInContext(
            blocks = lateBlocks,
            normalizedSources = lateBlocks.map { it.text },
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
        )
        assertEquals("ATRASADO.", lateBlocks[1].translation)

        val nightBlocks = listOf(
            TranslationBlock(text = "It's getting late at night.", x = 0f, y = 0f, width = 100f, height = 50f, symWidth = 14f, symHeight = 18f, angle = 0f).apply {
                translation = "Está ficando tarde da noite."
            },
            TranslationBlock(text = "Late.", x = 0f, y = 80f, width = 80f, height = 40f, symWidth = 14f, symHeight = 18f, angle = 0f).apply {
                translation = "Tarde."
            },
        )
        MegaTranslator.disambiguateBareLateInContext(
            blocks = nightBlocks,
            normalizedSources = nightBlocks.map { it.text },
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
        )
        assertEquals("Tarde.", nightBlocks[1].translation)

        val cleanTilde = postEditMachineTranslation(
            sourceText = "THANK YOU~",
            translatedText = "OBRIGADO\n~",
            targetLanguage = TextTranslatorLanguage.PORTUGUESE,
        )
        assertEquals("OBRIGADO~", cleanTilde)

        val cleanEllipsis = normalizeTranslationText("What...... . happened")
        assertFalse(cleanEllipsis.contains("...... ."), "Broken ellipsis '$cleanEllipsis'")
        assertEquals("CALL ME \"THE DRAGON", normalizeTranslationText("CALL ME\"THE DRAGON"))

        mockkStatic(Color::class)
        try {
            every { Color.red(any()) } answers { firstArg<Int>() ushr 16 and 0xFF }
            every { Color.green(any()) } answers { firstArg<Int>() ushr 8 and 0xFF }
            every { Color.blue(any()) } answers { firstArg<Int>() and 0xFF }
            every { Color.rgb(any<Int>(), any<Int>(), any<Int>()) } answers {
                (0xFF shl 24) or ((firstArg<Int>() and 0xFF) shl 16) or ((secondArg<Int>() and 0xFF) shl 8) or (thirdArg<Int>() and 0xFF)
            }
            var whiteDividerY: Int? = null
            val bmp = mockk<Bitmap>(relaxed = true) {
                every { width } returns 600
                every { height } returns 500
                every { getPixel(any(), any()) } answers {
                    val y = secondArg<Int>()
                    if (whiteDividerY != null && y in whiteDividerY!!..(whiteDividerY!! + 4)) Color.WHITE else Color.BLACK
                }
                every { getPixels(any(), any(), any(), any(), any(), any(), any()) } answers {
                    val dst = firstArg<IntArray>()
                    val offset = arg<Int>(1)
                    val stride = arg<Int>(2)
                    val y0 = arg<Int>(4)
                    val w = arg<Int>(5)
                    val h = arg<Int>(6)
                    for (ry in 0 until h) {
                        val y = y0 + ry
                        val color = if (whiteDividerY != null && y in whiteDividerY!!..(whiteDividerY!! + 4)) Color.WHITE else Color.BLACK
                        val rowStart = offset + ry * stride
                        for (rx in 0 until w) {
                            dst[rowStart + rx] = color
                        }
                    }
                }
            }
            val detector = PanelBarrierDetector(bmp, 600, 500)
            val line1 = TranslationBlock(
                text = "I AM THE KING OF",
                x = 180f, y = 90f, width = 260f, height = 30f, symWidth = 20f, symHeight = 30f, angle = 0f,
                balloonDetected = true, backgroundColor = Color.BLACK,
                layoutRegion = TranslationRegion(150f, 40f, 340f, 82f),
            )
            val line2 = TranslationBlock(
                text = "ALL DRAGONS, AS",
                x = 180f, y = 148f, width = 260f, height = 30f, symWidth = 20f, symHeight = 30f, angle = 0f,
                balloonDetected = true, backgroundColor = Color.BLACK,
                layoutRegion = TranslationRegion(150f, 144f, 340f, 36f),
            )
            assertFalse(
                detector.hasBarrierBetween(line1, line2),
                "Black narration box lines without white separator must not trigger panel barrier",
            )
            whiteDividerY = 132
            val dividerDetector = PanelBarrierDetector(bmp, 600, 500)
            assertTrue(
                dividerDetector.hasBarrierBetween(line1, line2),
                "Two distinct black narration boxes separated by a white horizontal border must stay split",
            )
        } finally {
            unmockkStatic(Color::class)
        }

        val protectedEntries = listOf(
            TranslationMemoryEntry(
                source = "Sung Jinwoo",
                target = "Sung Jinwoo",
                type = TranslationMemoryEntryType.NAME,
                isProtected = true,
            ),
        )
        val preparedName = TranslationGlossary.prepare("SUNG JINWOO", protectedEntries)
        val resolvedName = TranslationGlossary.resolve(preparedName, preparedName.textForTranslation, protectedEntries)
        assertTrue(resolvedName.contains("Sung Jinwoo", ignoreCase = true))
        assertNotEquals("sung jinwoo", resolvedName, "Glossary proper noun must keep Title Case, got '$resolvedName'")

        val extractedTerms = SeriesProperNounProtector.extractRecurringNames(
            sourceTexts = listOf("SUNG JINWOO is our strongest hunter!"),
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
        )
        val sungTerm = extractedTerms.firstOrNull { it.src.equals("SUNG JINWOO", ignoreCase = true) }
        assertTrue(sungTerm != null, "Expected SUNG JINWOO extracted in $extractedTerms")
        assertFalse(sungTerm!!.dst.contains("CANTADO", ignoreCase = true))

        // Centering check: upper lobe vs full contour center shifts upward into the wide chamber
        val cy = BalloonTextShaper.computeVisualCenterYFraction(
            contourLeftFractions = listOf(0.05f, 0.05f, 0.05f, 0.25f, 0.25f),
            contourRightFractions = listOf(0.95f, 0.95f, 0.95f, 0.75f, 0.75f),
        )
        assertTrue(cy in 0.30f..0.52f, "Expected balanced upper-lobe center in 0.30..0.52, got $cy")
    }

    @Test
    fun `ponto 5 and grok xai vs groq cloud separation and tomato id isolation hold`() {
        val transPrefs = TranslationPreferences(InMemoryPreferenceStore())
        assertEquals(12, transPrefs.autoTranslateMaxParallelPages().get())
        assertEquals(3, transPrefs.translationFont().get())
        assertTrue(transPrefs.liveTranslateOnline().get())
        assertTrue(transPrefs.autoTranslateAfterDownload().get())

        val tgPrefs = TelegramPreferences(InMemoryPreferenceStore())
        assertFalse(tgPrefs.enableTelegramCloud.get())

        assertEquals(TranslationLlmProvider.GROQ, TextTranslators.GROQ.llmProvider)
        assertEquals(TranslationLlmProvider.GROK, TextTranslators.GROK.llmProvider)
        assertEquals("https://api.groq.com/openai/v1/chat/completions", GROQ_CHAT_COMPLETIONS_URL)
        assertEquals("https://api.x.ai/v1/chat/completions", XAI_GROK_CHAT_COMPLETIONS_URL)
        assertNotEquals(transPrefs.llmApiKey(TranslationLlmProvider.GROQ).key(), transPrefs.llmApiKey(TranslationLlmProvider.GROK).key())

        val rawMangaId = 123456789L
        val animeId = AnimeHttpSource.toAnimeSourceId(rawMangaId)
        assertTrue(animeId < 0L, "Anime namespace bit-63 ID must stay strictly negative")
        assertNotEquals(rawMangaId, animeId)
    }

    @Test
    fun `ponto 7 telegram topic strictness and sha256 dedup hold`() {
        val synced = listOf(
            LocalSyncedHashRecord(
                dedupKey = TelegramCloudManager.buildLocalDedupKey("Solo Leveling", "Cap. 189 [Traduzido]"),
                sha256 = "abc123",
                sizeBytes = 2048L,
                seriesTitle = "Solo Leveling",
                chapterName = "Cap. 189 [Traduzido]",
                remoteFileId = "BQAC_TR",
            ),
        )
        val cloudIdx = listOf(
            CloudManga(
                title = "Solo Leveling",
                chapters = mutableListOf(CloudChapter(name = "Cap. 189 [Traduzido]", messageId = 10L, fileId = 1, remoteFileId = "BQAC_TR")),
            ),
        )
        assertTrue(
            TelegramCloudManager.isAlreadySyncedInCloud("Solo Leveling", "Cap. 189 [Traduzido]", "abc123", 2048L, synced, cloudIdx),
        )
        assertFalse(
            TelegramCloudManager.isAlreadySyncedInCloud("Solo Leveling", "Cap. 189", "def456", 2048L, synced, cloudIdx),
        )
    }

    @Test
    fun `ponto 8 discord rpc uses Project Nox name WATCHING for anime and square cover framing`() {
        val prefs = DiscordPreferences(MutableTestPrefStore()).apply {
            enabled().set(true)
            showCover().set(true)
            showTitle().set(true)
            showProgress().set(true)
        }
        val mgr = DiscordRichPresenceManager(prefs, clockMs = { 30_000L })

        val animeSnap = mgr.updateAnimePresence(
            title = "Frieren",
            episodeLabel = "Episódio 28",
            positionMs = 60_000L,
            durationMs = 1_440_000L,
            isPaused = false,
            coverUrl = "https://cdn.example.org/frieren-poster.jpg",
        )
        val animeGw = DiscordRichPresenceManager.buildGatewayActivity(animeSnap)
        assertEquals("Project Nox", animeGw.name)
        assertEquals(3, animeGw.type) // ActivityType.WATCHING
        assertEquals("Frieren", animeGw.details)
        assertEquals("Episódio 28 · 01:00/24:00", animeGw.state)
        assertTrue(animeGw.assets?.largeImage?.contains("wsrv.nl/?url=") == true)
        assertTrue(animeGw.assets?.largeImage?.contains("fit=contain") == true)

        val browseSnap = mgr.updateCustomNavigationPresence(
            actionLabel = "Explorando AllManga",
            contextLabel = "Catálogo • Project Nox",
            smallLabel = "AllManga",
            screen = DiscordAppScreen.BROWSE_SOURCE,
        )
        val browseGw = DiscordRichPresenceManager.buildGatewayActivity(browseSnap)
        assertEquals("Project Nox", browseGw.name)
        assertEquals(0, browseGw.type) // ActivityType.PLAYING
        assertEquals("Explorando AllManga", browseGw.details)

        val privCover = DiscordCoverFraming.resolveCoverAsset(
            coverUrl = "tg://resolve?id=1",
            showCover = true,
            isLocalOrPrivate = false,
            isNsfw = false,
            hideNsfw = true,
        )
        assertEquals(DiscordCoverMode.NOX_LOGO_FALLBACK, privCover.mode)
    }

    @Test
    fun `closed dark boxes do not merge across staggered narration panels`() {
        val topBox = eu.kanade.translation.model.TranslationBlock(
            text = "He waited until midnight.",
            width = 220f,
            height = 44f,
            x = 80f,
            y = 100f,
            symHeight = 20f,
            symWidth = 14f,
            angle = 0f,
            layoutRegion = eu.kanade.translation.model.TranslationRegion(70f, 90f, 240f, 70f),
            backgroundColor = 0xFF101010.toInt(),
            balloonDetected = true,
        )
        val bottomStaggeredBox = eu.kanade.translation.model.TranslationBlock(
            text = "Then the bell rang.",
            width = 220f,
            height = 44f,
            x = 180f,
            y = 152f,
            symHeight = 20f,
            symWidth = 14f,
            angle = 0f,
            layoutRegion = eu.kanade.translation.model.TranslationRegion(170f, 145f, 240f, 70f),
            backgroundColor = 0xFF121212.toInt(),
            balloonDetected = true,
        )
        val grouped = eu.kanade.translation.model.TranslationBlockGrouper.group(listOf(topBox, bottomStaggeredBox))
        assertEquals(2, grouped.size)
    }

    @Test
    fun `deduplicateSameBalloonBlocks drops shorter fragment overlapping source pixels`() {
        val full = eu.kanade.translation.model.TranslationBlock(
            text = "That guy is far stronger than any ranker we saw.",
            translation = "Esse cara é muito mais forte que qualquer ranker que vimos.",
            width = 336f,
            height = 116f,
            x = 190f,
            y = 413f,
            symHeight = 20f,
            symWidth = 14f,
            angle = 0f,
            layoutRegion = eu.kanade.translation.model.TranslationRegion(169f, 348f, 303f, 246f),
        )
        val nestedFrag = eu.kanade.translation.model.TranslationBlock(
            text = "ranker we saw.",
            translation = "ranker que vimos.",
            width = 90f,
            height = 40f,
            x = 420f,
            y = 480f,
            symHeight = 20f,
            symWidth = 14f,
            angle = 0f,
            layoutRegion = eu.kanade.translation.model.TranslationRegion(475f, 384f, 100f, 199f),
        )
        val deduped = eu.kanade.translation.ChapterTranslator.deduplicateSameBalloonBlocks(listOf(full, nestedFrag))
        assertEquals(1, deduped.size)
        assertEquals(full.text, deduped.single().text)
    }

    @Test
    fun `proper noun protector protects vocative and person-context surnames in ALL-CAPS`() {
        val learned = eu.kanade.translation.translator.SeriesProperNounProtector.extractRecurringNames(
            sourceTexts = listOf(
                "HEY, SONG!",
                "SUNG IS COMING BACK!",
                "The song was great.",
                "It was sung softly!",
            ),
            fromLang = eu.kanade.translation.recognizer.TextRecognizerLanguage.ENGLISH,
        )
        val sources = learned.map { it.src.lowercase() }.toSet()
        assertTrue(sources.contains("song"))
        assertTrue(sources.contains("sung"))
        assertEquals("Song", learned.first { it.src.equals("song", ignoreCase = true) }.dst)
        assertEquals("Sung", learned.first { it.src.equals("sung", ignoreCase = true) }.dst)

        val falsePositiveTest = eu.kanade.translation.translator.SeriesProperNounProtector.extractRecurringNames(
            sourceTexts = listOf("The song is loud.", "Sing a song!"),
            fromLang = eu.kanade.translation.recognizer.TextRecognizerLanguage.ENGLISH,
        )
        assertTrue(falsePositiveTest.none { it.src.equals("song", ignoreCase = true) })
    }

    @Test
    fun `normalizeTranslationText repairs uppercase OCR digit lookalikes without breaking codes`() {
        val repaired = eu.kanade.translation.model.normalizeTranslationText(
            "TH4T 1S WH0 WE S4W S00N — LV100 PS4 C4",
        )
        assertTrue(repaired.contains("THAT IS WHO WE SAW SOON"))
        assertTrue(repaired.contains("LV100"))
        assertTrue(repaired.contains("PS4"))
        assertTrue(repaired.contains("C4"))
    }

    @Test
    fun `recovery policy preserves solo first person speech inside balloons`() {
        val solo = eu.kanade.translation.model.TranslationBlock(
            text = "I...",
            width = 48f,
            height = 24f,
            x = 120f,
            y = 120f,
            symHeight = 20f,
            symWidth = 14f,
            angle = 0f,
            balloonDetected = true,
        )
        assertTrue(eu.kanade.translation.model.TranslationRecoveryPolicy.isTranslatable(solo))
    }

    @Test
    fun `opencv local inpaint skips uniform near-white detected balloons even if flagged sfx`() {
        val nearWhiteBalloon = eu.kanade.translation.model.TranslationBlock(
            text = "YEAH!",
            translation = "SIM!",
            width = 120f,
            height = 48f,
            x = 100f,
            y = 100f,
            symHeight = 20f,
            symWidth = 14f,
            angle = 0f,
            backgroundColor = 0xFFEFEBEF.toInt(),
            balloonDetected = true,
            regionType = eu.kanade.translation.model.TranslationBlock.REGION_TYPE_SFX,
        )
        assertFalse(eu.kanade.translation.detection.OpenCvPageInpainter.isEligibleForLocalInpaint(nearWhiteBalloon))
    }

    @Test
    fun `normalizeTranslationText preserves NOXTERM placeholders verbatim while fixing OCR digits`() {
        val out = eu.kanade.translation.model.normalizeTranslationText(
            "O nome é NOXTERM0000ZXQ e WH0 S00N TH4T 1S",
        )
        assertTrue(out.contains("NOXTERM0000ZXQ"))
        assertTrue(out.contains("WHO SOON THAT IS"))
    }

    @Test
    fun `TranslationGlossary resolves digit-corrupted NOXTERMOOOOZXQ back to protected term`() {
        val entries = listOf(
            eu.kanade.translation.memory.TranslationMemoryEntry(
                source = "Sung Jinwoo",
                target = "Sung Jinwoo",
                type = eu.kanade.translation.memory.TranslationMemoryEntryType.NAME,
                isProtected = true,
            ),
            eu.kanade.translation.memory.TranslationMemoryEntry(
                source = "Rank E",
                target = "Rank E",
                type = eu.kanade.translation.memory.TranslationMemoryEntryType.TERM,
                isProtected = true,
            ),
        )
        val prepared = eu.kanade.translation.memory.TranslationGlossary.prepare(
            "Sung Jinwoo is Rank E",
            entries,
        )
        val restored = eu.kanade.translation.memory.TranslationGlossary.resolve(
            prepared,
            "NOXTERMOOOOZXQ é NOXTERMOOO1ZXQ",
            entries,
        )
        assertEquals("Sung Jinwoo é Rank E", restored)
    }

    @Test
    fun `deduplicateSameBalloonBlocks drops multi-line vertical-slice OCR fragment inside sourceRegions`() {
        val line1 = eu.kanade.translation.model.TranslationRegion(190f, 413f, 336f, 36f)
        val line2 = eu.kanade.translation.model.TranslationRegion(195f, 451f, 328f, 36f)
        val line3 = eu.kanade.translation.model.TranslationRegion(200f, 489f, 320f, 38f)
        val full = eu.kanade.translation.model.TranslationBlock(
            text = "YOU HAVE RUINED ALL MY PREPARATIONS!",
            translation = "Você arruinou todos os meus preparativos!",
            width = 336f,
            height = 116f,
            x = 190f,
            y = 413f,
            symHeight = 35f,
            symWidth = 28f,
            angle = 0f,
            layoutRegion = eu.kanade.translation.model.TranslationRegion(169f, 348f, 303f, 246f),
            sourceRegions = listOf(line1, line2, line3),
        )
        val verticalSlice = eu.kanade.translation.model.TranslationBlock(
            text = "E\nLMY\nONS!",
            translation = "E\nmeu bem\nvamos!",
            width = 102f,
            height = 110f,
            x = 422f,
            y = 418f,
            symHeight = 30f,
            symWidth = 24f,
            angle = 0f,
            layoutRegion = eu.kanade.translation.model.TranslationRegion(475f, 384f, 100f, 199f),
        )
        val deduped = eu.kanade.translation.ChapterTranslator.deduplicateSameBalloonBlocks(listOf(full, verticalSlice))
        assertEquals(1, deduped.size)
        assertEquals(full.text, deduped.single().text)
    }

    @Test
    fun `stepped non-overlapping dark narration boxes stay separate even without trailing period`() {
        val topBox = eu.kanade.translation.model.TranslationBlock(
            text = "THIS HUMAN'S NAME IS SUNG JINWOO",
            width = 223f,
            height = 107f,
            x = 145f,
            y = 1600f,
            symHeight = 29f,
            symWidth = 18f,
            angle = 0f,
            layoutRegion = eu.kanade.translation.model.TranslationRegion(145f, 1572f, 272f, 217f),
            backgroundColor = 0xFF000000.toInt(),
            balloonDetected = true,
        )
        val bottomBox = eu.kanade.translation.model.TranslationBlock(
            text = "HE IS A YOUNG MAN WHO IS AN E-RANK HUNTER",
            width = 341f,
            height = 139f,
            x = 237f,
            y = 1874f,
            symHeight = 26f,
            symWidth = 16f,
            angle = 0f,
            layoutRegion = eu.kanade.translation.model.TranslationRegion(200f, 1797f, 414f, 278f),
            backgroundColor = 0xFF000000.toInt(),
            balloonDetected = true,
        )
        val grouped = eu.kanade.translation.model.TranslationBlockGrouper.group(listOf(topBox, bottomBox))
        assertEquals(2, grouped.size)
    }

    @Test
    fun `dark narration boxes separated by vertical gap greater than 2_6x symH stay separate even on shared layout`() {
        val shared = eu.kanade.translation.model.TranslationRegion(140f, 1572f, 438f, 484f)
        val topBox = eu.kanade.translation.model.TranslationBlock(
            text = "THIS HUMAN'S NAME IS SUNG JINWOO",
            width = 223f,
            height = 107f,
            x = 145f,
            y = 1600f,
            symHeight = 29f,
            symWidth = 18f,
            angle = 0f,
            layoutRegion = shared,
            backgroundColor = 0xFF000000.toInt(),
            balloonDetected = true,
        )
        val bottomBox = eu.kanade.translation.model.TranslationBlock(
            text = "HE IS A YOUNG MAN WHO IS AN E-RANK HUNTER",
            width = 341f,
            height = 139f,
            x = 237f,
            y = 1874f,
            symHeight = 26f,
            symWidth = 16f,
            angle = 0f,
            layoutRegion = shared,
            backgroundColor = 0xFF000000.toInt(),
            balloonDetected = true,
        )
        val grouped = eu.kanade.translation.model.TranslationBlockGrouper.group(listOf(topBox, bottomBox))
        assertEquals(2, grouped.size)
    }

    @Test
    fun `aot inpaint skips opaque uniform near-white speech bubble even when balloonDetected is false`() {
        val borderlessLightBubble = eu.kanade.translation.model.TranslationBlock(
            text = "JOPHIEL AND GABRIEL.",
            translation = "Jofiel e Gabriel.",
            width = 308f,
            height = 113f,
            x = 295f,
            y = 2328f,
            symHeight = 45f,
            symWidth = 26f,
            angle = 0f,
            backgroundColor = 0xFFE7E7E7.toInt(),
            balloonDetected = false,
        )
        assertFalse(eu.kanade.translation.detection.AotPageInpainter.needsAotInpaint(borderlessLightBubble))
    }

    @Test
    fun `deleting translation preserves masks coordinates and fragments so splitting balloons works cleanly`() {
        val leftSource = eu.kanade.translation.model.TranslationRegion(40f, 80f, 140f, 70f)
        val rightSource = eu.kanade.translation.model.TranslationRegion(240f, 90f, 150f, 70f)
        val combinedMask = eu.kanade.translation.detection.DbnetCleanupMask.fromRuns(
            600,
            600,
            intArrayOf(
                100, 50, 100, // left half mask run
                100, 250, 110, // right half mask run
            ),
        )
        val merged = eu.kanade.translation.model.TranslationBlock(
            text = "FIRST BALLOON SECOND BALLOON",
            translation = "PRIMEIRO BALÃO SEGUNDO BALÃO",
            x = 40f,
            y = 80f,
            width = 350f,
            height = 80f,
            symHeight = 20f,
            symWidth = 14f,
            angle = 0f,
            layoutRegion = eu.kanade.translation.model.TranslationRegion(30f, 70f, 370f, 100f),
            cleanupRegion = eu.kanade.translation.model.TranslationRegion(35f, 75f, 360f, 90f),
            balloonDetected = true,
            sourceRegions = listOf(leftSource, rightSource),
            sourceTexts = listOf("FIRST BALLOON", "SECOND BALLOON"),
            sourceCleanupRegions = listOf(leftSource, rightSource),
            dbnetCleanupMask = combinedMask,
            bubblePopCleanupMask = combinedMask,
            balloonCompartmentId = 3,
        )

        // Step 1: Delete translation without destroying block metadata, masks, or coordinates.
        merged.translation = ""
        assertEquals(2, merged.sourceRegions.size)
        assertEquals(2, merged.sourceTexts.size)
        assertNotNull(merged.dbnetCleanupMask)
        assertNotNull(merged.bubblePopCleanupMask)
        assertNotNull(merged.layoutRegion)
        assertNotNull(merged.cleanupRegion)

        // Step 2a: Split via source fragment after deletion.
        val fragSplit = merged.splitAtSourceFragment(0)
        assertNotNull(fragSplit)
        assertEquals(2, fragSplit!!.size)
        assertEquals("FIRST BALLOON", fragSplit[0].text)
        assertEquals("SECOND BALLOON", fragSplit[1].text)
        assertTrue(fragSplit[0].balloonDetected && fragSplit[1].balloonDetected)
        assertNotNull(fragSplit[0].dbnetCleanupMask)
        assertNotNull(fragSplit[1].dbnetCleanupMask)
        assertNotNull(fragSplit[0].bubblePopCleanupMask)
        assertNotNull(fragSplit[1].bubblePopCleanupMask)
        assertNotNull(fragSplit[0].layoutRegion)
        assertNotNull(fragSplit[1].layoutRegion)
        assertTrue(fragSplit[0].layoutRegion!!.x + fragSplit[0].layoutRegion!!.width <= fragSplit[1].layoutRegion!!.x)

        // Step 2b: Split geometrically horizontally after deletion — must also preserve partitioned sources & clipped masks.
        val (geoLeft, geoRight) = eu.kanade.translation.model.TranslationBlockSplitHelper.splitBlockGeometrically(
            merged,
            horizontal = true,
        )
        assertEquals("FIRST BALLOON", geoLeft.text)
        assertEquals("SECOND BALLOON", geoRight.text)
        assertEquals(listOf(leftSource), geoLeft.sourceRegions)
        assertEquals(listOf(rightSource), geoRight.sourceRegions)
        assertNotNull(geoLeft.dbnetCleanupMask)
        assertNotNull(geoRight.dbnetCleanupMask)
        assertTrue(geoLeft.layoutRegion!!.x + geoLeft.layoutRegion!!.width <= geoRight.layoutRegion!!.x)
    }

    private class MutableTestPrefStore : PreferenceStore {
        private val map = ConcurrentHashMap<String, Any?>()

        private fun <T> pref(key: String, default: T): Preference<T> = object : Preference<T> {
            private val flow = MutableStateFlow(default)
            override fun key(): String = key
            @Suppress("UNCHECKED_CAST")
            override fun get(): T = (map[key] as? T) ?: default
            override fun set(value: T) {
                map[key] = value
                flow.value = value
            }
            override fun isSet(): Boolean = map.containsKey(key)
            override fun delete() {
                map.remove(key)
                flow.value = default
            }
            override fun defaultValue(): T = default
            override fun changes(): Flow<T> = flow
            override fun stateIn(scope: CoroutineScope): StateFlow<T> =
                flow.map { get() }.stateIn(scope, SharingStarted.Eagerly, get())
        }

        override fun getString(key: String, defaultValue: String): Preference<String> = pref(key, defaultValue)
        override fun getLong(key: String, defaultValue: Long): Preference<Long> = pref(key, defaultValue)
        override fun getInt(key: String, defaultValue: Int): Preference<Int> = pref(key, defaultValue)
        override fun getFloat(key: String, defaultValue: Float): Preference<Float> = pref(key, defaultValue)
        override fun getBoolean(key: String, defaultValue: Boolean): Preference<Boolean> = pref(key, defaultValue)
        override fun getStringSet(key: String, defaultValue: Set<String>): Preference<Set<String>> = pref(key, defaultValue)
        override fun <T> getObjectFromString(
            key: String,
            defaultValue: T,
            serializer: (T) -> String,
            deserializer: (String) -> T,
        ): Preference<T> = pref(key, defaultValue)
        override fun <T> getObjectFromInt(
            key: String,
            defaultValue: T,
            serializer: (T) -> Int,
            deserializer: (Int) -> T,
        ): Preference<T> = pref(key, defaultValue)
        override fun <T> getObjectSetFromStringSet(
            key: String,
            defaultValue: Set<T>,
            serializer: (T) -> String,
            deserializer: (String) -> T?,
        ): Preference<Set<T>> = pref(key, defaultValue)
        override fun getAll(): Map<String, *> = map
    }

    @Test
    fun blockA_liveFastOcrAndLHyphenNormalization() {
        assertEquals("I PUT IN?!", normalizeTranslationText("L-PUT-IN?!"))
        assertEquals("SELF-DEFENSE", normalizeTranslationText("SELF-DEFENSE"))

        val crispBlock = OcrTextBlock(
            text = "HELLO THERE",
            x = 100f,
            y = 100f,
            width = 160f,
            height = 48f,
            symbolWidth = 14f,
            symbolHeight = 20f,
            angle = 0f,
            confidence = 0.92f,
        )
        val denseCrispBlocks = List(7) { idx ->
            crispBlock.copy(y = 100f + idx * 70f)
        }
        assertFalse(
            MegaOcrConsensus.needsSecondaryCrossCheck(
                blocks = denseCrispBlocks,
                language = TextRecognizerLanguage.ENGLISH,
                fastLive = true,
            ),
        )
        assertFalse(
            MegaOcrConsensus.needsSecondaryCrossCheck(
                blocks = listOf(crispBlock),
                language = TextRecognizerLanguage.ENGLISH,
                fastLive = true,
            ),
        )
        assertTrue(
            MegaOcrConsensus.needsSecondaryCrossCheck(
                blocks = listOf(crispBlock.copy(confidence = 0.60f)),
                language = TextRecognizerLanguage.ENGLISH,
                fastLive = true,
            ),
        )
        assertTrue(
            MegaOcrConsensus.needsSecondaryCrossCheck(
                blocks = listOf(crispBlock),
                language = TextRecognizerLanguage.ENGLISH,
                fastLive = false,
            ),
        )
        assertTrue(
            MegaOcrConsensus.needsSecondaryCrossCheck(
                blocks = emptyList(),
                language = TextRecognizerLanguage.ENGLISH,
                fastLive = true,
            ),
        )
    }

    @Test
    fun blockA_contourCenterYIgnoresNarrowTailSlices() {
        // Oval body in slices 0..14, narrow balloon tail in slices 15..19
        val leftFracs = List(20) { i -> if (i < 15) 0.15f else 0.45f }
        val rightFracs = List(20) { i -> if (i < 15) 0.85f else 0.52f }
        val centerY = BalloonTextShaper.computeVisualCenterYFraction(leftFracs, rightFracs)
        assertTrue(centerY in 0.36f..0.52f, "Expected tail-free centerY in 0.36..0.52, got $centerY")
    }

    @Test
    fun blockA_connectedBubbleFontNormalizerAndDeduplication() {
        val b1 = TranslationBlock(
            text = "YOU ARE ALREADY DEAD.",
            translation = "VOCÊ JÁ ESTÁ MORTO.",
            x = 100f,
            y = 100f,
            width = 180f,
            height = 120f,
            symWidth = 14f,
            symHeight = 22f,
            angle = 0f,
            balloonDetected = true,
            balloonInstanceKeys = listOf("b_shared"),
        )
        val b2 = TranslationBlock(
            text = "ALREADY DEAD.",
            translation = "VOCÊ JÁ ESTÁ MORTO.",
            x = 110f,
            y = 125f,
            width = 160f,
            height = 90f,
            symWidth = 14f,
            symHeight = 22f,
            angle = 0f,
            balloonDetected = true,
            balloonInstanceKeys = listOf("b_shared"),
        )
        val deduped = eu.kanade.translation.ChapterTranslator.deduplicateSameBalloonBlocks(listOf(b1, b2))
        assertEquals(1, deduped.size)
        assertEquals("VOCÊ JÁ ESTÁ MORTO.", deduped.first().translation)
    }

    @Test
    fun blockA_matureTitleOmittedAndRefusalFallbackDetected() {
        val req = formatComicTranslationRequest(
            context = ComicTranslationContext(
                mangaTitle = "NSFW Gore Adult Taboo Title",
                chapterName = "Ch. 12",
            ),
            inputJson = """{"0":{"0":"Stop!"}}""",
            glossary = "",
        )
        assertFalse(req.contains("NSFW Gore Adult Taboo Title"))
        assertTrue(TranslationRefusalDetector.isRefusalThrowable(IllegalStateException("Gemini blocked: PROHIBITED_CONTENT")))
        assertTrue(TranslationRefusalDetector.isRefusalThrowable(IllegalStateException("finish_reason=SAFETY")))
        assertTrue(TranslationRefusalDetector.isRefusalText("Desculpe, não posso traduzir conteúdo explícito."))
        assertFalse(TranslationRefusalDetector.isRefusalText("Desculpe!"))
    }

    @Test
    fun blockB_largeCbzNeverSplitsAndRequiresTdlibAbove20Mb() {
        val over20Mb = TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES + 1L
        assertEquals(
            TelegramCloudManager.SingleFileUploadRoute.SHARED_TDLIB_SINGLE_FILE,
            TelegramCloudManager.resolveSingleFileUploadRoute(
                fileSizeBytes = over20Mb,
                sharedTdlibReady = true,
                ownTdlibReady = false,
                hasBotToken = true,
            ),
        )
        assertEquals(
            TelegramCloudManager.SingleFileUploadRoute.BLOCKED_NEEDS_TDLIB,
            TelegramCloudManager.resolveSingleFileUploadRoute(
                fileSizeBytes = over20Mb,
                sharedTdlibReady = false,
                ownTdlibReady = false,
                hasBotToken = true,
            ),
        )
        assertEquals(
            TelegramCloudManager.SingleFileUploadRoute.BOT_API_SINGLE_FILE,
            TelegramCloudManager.resolveSingleFileUploadRoute(
                fileSizeBytes = TelegramCloudManager.BOT_API_MAX_GETFILE_BYTES,
                sharedTdlibReady = false,
                ownTdlibReady = false,
                hasBotToken = true,
            ),
        )
    }

    @Test
    fun blockC_extensionLanguageNormalizationDedupsCase() {
        val norm = eu.kanade.domain.extension.interactor.GetExtensionLanguages::normalizeLanguageCode
        val deduped = listOf("zh-tw", "ZH-TW", "zh-TW", "pt-br", "PT-BR", "en", "EN")
            .map(norm)
            .distinct()
        assertEquals(listOf("zh-TW", "pt-BR", "en"), deduped)
    }

    @Test
    fun blockC_catalogNotValidatedRespectsLocale() {
        val prev = java.util.Locale.getDefault()
        try {
            java.util.Locale.setDefault(java.util.Locale.US)
            val enEntry = eu.kanade.translation.translator.TranslatorEngineCatalog.all.first { it.overallScore == null }
            assertEquals("Not validated", enEntry.formattedScore)
            java.util.Locale.setDefault(java.util.Locale("pt", "BR"))
            assertEquals("Não validado", enEntry.formattedScore)
        } finally {
            java.util.Locale.setDefault(prev)
        }
    }

    @Test
    fun bloco1_harmonizeDialogueCasingMatchesUppercaseSiblings() {
        val b1 = TranslationBlock(
            text = "ARE YOU OKAY?!",
            translation = "VOCÊ ESTÁ BEM?!",
            x = 100f,
            y = 100f,
            width = 160f,
            height = 80f,
            symWidth = 12f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = true,
            regionType = TranslationBlock.REGION_TYPE_DIALOGUE,
        )
        val b2 = TranslationBlock(
            text = "l FEEL LIKE THIS",
            translation = "Sinto que preciso deixar isso claro.",
            x = 280f,
            y = 120f,
            width = 180f,
            height = 90f,
            symWidth = 12f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = true,
            regionType = TranslationBlock.REGION_TYPE_DIALOGUE,
        )
        val caption = TranslationBlock(
            text = "MEANWHILE...",
            translation = "Enquanto isso...",
            x = 40f,
            y = 40f,
            width = 120f,
            height = 40f,
            symWidth = 12f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = false,
            captionOnly = true,
            regionType = TranslationBlock.REGION_TYPE_CAPTION,
        )
        eu.kanade.translation.ChapterTranslator.harmonizeDialogueCasing(listOf(b1, b2, caption))
        assertEquals("SINTO QUE PRECISO DEIXAR ISSO CLARO.", b2.translation)
        assertEquals("Enquanto isso...", caption.translation)
    }

    @Test
    fun bloco1_verticalStackedDuplicatesWithZeroIoUCollapse() {
        val upper = TranslationBlock(
            text = "YOU ARE ALREADY DEAD.",
            translation = "VOCÊ JÁ ESTÁ MORTO.",
            x = 100f,
            y = 100f,
            width = 180f,
            height = 40f,
            symWidth = 12f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = true,
        )
        val lower = TranslationBlock(
            text = "ALREADY DEAD",
            translation = "VOCÊ JÁ ESTÁ MORTO!",
            x = 105f,
            y = 165f,
            width = 170f,
            height = 35f,
            symWidth = 12f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = true,
        )
        val deduped = eu.kanade.translation.ChapterTranslator.deduplicateSameBalloonBlocks(listOf(upper, lower))
        assertEquals(1, deduped.size)
        assertEquals(2, deduped.first().sourceRegions.size)
    }

    @Test
    fun bloco1_ensureAllBalloonTextErasedMarksOrAbsorbsDroppedGlyphs() {
        val host = TranslationBlock(
            text = "WHAT IS THIS?",
            translation = "O QUE É ISSO?",
            x = 100f,
            y = 100f,
            width = 200f,
            height = 120f,
            symWidth = 12f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = true,
            layoutRegion = TranslationRegion(90f, 90f, 220f, 140f),
        )
        val droppedInside = TranslationBlock(
            text = "10!",
            translation = "",
            x = 120f,
            y = 95f,
            width = 40f,
            height = 25f,
            symWidth = 12f,
            symHeight = 20f,
            angle = 0f,
            balloonDetected = true,
        )
        val list = mutableListOf(host)
        eu.kanade.translation.ChapterTranslator.ensureAllBalloonTextErased(list, listOf(droppedInside))
        assertEquals(1, list.size)
        assertTrue(list.first().sourceRegions.size >= 2)
    }

    @Test
    fun bloco1_qualityGuardAndRefusalFallbackEndToEnd() = kotlinx.coroutines.runBlocking {
        assertTrue(
            eu.kanade.translation.translator.TranslationQualityGuard.shouldRetry(
                sourceText = "THE TRUTH PUT IN",
                translatedText = "DESSES PUT THE IN?",
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
            ),
        )

        val blockedPrimary = object : eu.kanade.translation.translator.TextTranslator {
            override val fromLang = TextRecognizerLanguage.ENGLISH
            override val toLang = TextTranslatorLanguage.PORTUGUESE
            override suspend fun translate(
                pages: MutableMap<String, eu.kanade.translation.model.PageTranslation>,
                context: ComicTranslationContext,
            ) {
                throw IllegalStateException("HTTP 451 PROHIBITED_CONTENT safety_block")
            }
            override fun close() {}
        }
        val uncensoredFallback = object : eu.kanade.translation.translator.TextTranslator {
            override val fromLang = TextRecognizerLanguage.ENGLISH
            override val toLang = TextTranslatorLanguage.PORTUGUESE
            override suspend fun translate(
                pages: MutableMap<String, eu.kanade.translation.model.PageTranslation>,
                context: ComicTranslationContext,
            ) {
                pages.values.flatMap { it.blocks }.forEach { b ->
                    b.translation = "TRADUÇÃO SEM CENSURA CONCLUÍDA"
                }
            }
            override fun close() {}
        }
        val reliable = eu.kanade.translation.translator.ReliableTextTranslator(
            delegate = blockedPrimary,
            retryFactory = { blockedPrimary },
            fallbackFactory = null,
            refusalFallbackFactory = { uncensoredFallback },
        )
        val block = TranslationBlock(
            text = "EXPLICIT ADULT DIALOGUE",
            translation = "",
            x = 10f,
            y = 10f,
            width = 100f,
            height = 40f,
            symWidth = 10f,
            symHeight = 16f,
            angle = 0f,
        )
        val pages = mutableMapOf("0" to eu.kanade.translation.model.PageTranslation(mutableListOf(block), 800f, 1200f))
        reliable.translate(pages, ComicTranslationContext(mangaTitle = "+18 Title", chapterName = "Ch 1"))
        assertEquals("TRADUÇÃO SEM CENSURA CONCLUÍDA", block.translation)
    }

    @Test
    fun bloco1_contractionSpacingAndLeakGuard() {
        assertEquals("IT'S A MIRACLE!", normalizeTranslationText("IT'SA MIRACLE!"))
        assertEquals("THAT'S THE WAY", normalizeTranslationText("THAT'STHE WAY"))
        assertTrue(
            eu.kanade.translation.translator.TranslationQualityGuard.shouldRetry(
                sourceText = "GRAB MY FOOTWORK NOTES",
                translatedText = "PEGUE MINHAS FOOTWORK NOTES",
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
            ),
        )
    }

    @Test
    fun bloco1_emptyPageRescueMixedLuminanceStatsAndNoiseFilter() {
        val pixels = IntArray(540 * 493) { idx ->
            val x = idx % 540
            if (x < 270) (0xFF shl 24) or (30 shl 16) or (30 shl 8) or 35 else (0xFF shl 24) or (240 shl 16) or (240 shl 8) or 245
        }
        val stats = eu.kanade.translation.recognizer.OcrContrastRescuer.computeLuminanceStats(pixels)
        assertTrue(!stats.needsRescue, "Mixed-band dark+white webtoon strip reports high global contrast ($stats)")

        val coverLogoFragment = TranslationBlock(
            text = "s de w rp",
            x = 20f,
            y = 40f,
            width = 90f,
            height = 35f,
            symWidth = 10f,
            symHeight = 14f,
            angle = 0f,
            balloonDetected = false,
        )
        assertTrue(eu.kanade.translation.ChapterTranslator.isLikelyFragmentedArtworkNoise(coverLogoFragment))

        val genuineShout = TranslationBlock(
            text = "HUH?",
            x = 20f,
            y = 40f,
            width = 60f,
            height = 30f,
            symWidth = 12f,
            symHeight = 18f,
            angle = 0f,
            balloonDetected = false,
        )
        assertFalse(eu.kanade.translation.ChapterTranslator.isLikelyFragmentedArtworkNoise(genuineShout))
    }

    @Test
    fun bloco3_recommendationsStructuralTagsToneFilterAndAdditiveMerge() {
        val filter = eu.kanade.tachiyomi.data.recommendations.RecommendationRelevanceFilter

        // Format/structural tags must never match recommendations by themselves
        val thematicA = filter.filterThematicGenres(listOf("Manhwa", "Full Color", "Long Strip", "Gore", "Action", "Survival"))
        val thematicB = filter.filterThematicGenres(listOf("Manhwa", "Full Color", "Webtoon", "Otome Isekai", "Romance", "Shoujo"))
        assertTrue("gore" in thematicA && "manhwa" !in thematicA && "full color" !in thematicA)
        assertTrue("otome isekai" in thematicB && "manhwa" !in thematicB)

        // Jarring tonal mismatch rejected
        assertFalse(filter.isToneCompatible(thematicA, thematicB, "The Villainess Lives Again"))

        // Compatible dark action series accepted
        val thematicCompatible = filter.filterThematicGenres(listOf("Manhwa", "Action", "Thriller", "Seinen"))
        assertTrue(filter.isToneCompatible(thematicA, thematicCompatible, "Sweet Home"))

        // Additive merge preserves initial cards without wiping them when delayed sources arrive
        val m1 = tachiyomi.domain.manga.model.Manga.create().copy(id = 10L, title = "Existing A")
        val m2 = tachiyomi.domain.manga.model.Manga.create().copy(id = 20L, title = "Existing B")
        val m3 = tachiyomi.domain.manga.model.Manga.create().copy(id = 30L, title = "Delayed C")
        val merged = filter.mergeAdditiveById(listOf(m1, m2), listOf(m2, m3), limit = 12)
        assertEquals(listOf(10L, 20L, 30L), merged.map { it.id })
    }

    @Test
    fun bloco3_languageCanonicalDedupAndObsidianAmoledColors() {
        val canon = listOf("pt-br", "PT-BR", "pt_br", "EN", "en", "zh-cn", "zh_CN")
            .map { eu.kanade.tachiyomi.util.system.LocaleHelper.canonicalizeLanguageCode(it) }
            .distinct()
        assertEquals(listOf("pt-BR", "en", "zh-CN"), canon)

        val amoledObsidian = eu.kanade.presentation.theme.colorscheme.NoxObsidianPurpleColorScheme.getColorScheme(
            isDark = true,
            isAmoled = true,
            overrideDarkSurfaceContainers = true,
        )
        assertEquals(androidx.compose.ui.graphics.Color.Black, amoledObsidian.background)
        assertEquals(androidx.compose.ui.graphics.Color.Black, amoledObsidian.surface)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF0A0612), amoledObsidian.surfaceContainer)
        assertEquals(androidx.compose.ui.graphics.Color(0xFF120B20), amoledObsidian.surfaceContainerHigh)
    }

    @Test
    fun bloco3_issue60SavedFiltersWithoutQueryAndMangaUpdatesPreservation() {
        // Empty-query filter summary should not be blank or dropped by SavedSearch normalization
        val prefsStore = tachiyomi.core.common.preference.InMemoryPreferenceStore()
        val savedPrefs = eu.kanade.domain.feed.SavedSearchPreferences(prefsStore)
        val entry = savedPrefs.add(
            sourceId = 42L,
            name = "",
            query = "",
            filtersJson = "[{\"name\":\"Audio\",\"value\":\"Dublado\"}]",
        )
        val reloaded = savedPrefs.forSource(42L)
        assertEquals(1, reloaded.size)
        assertEquals("", reloaded.first().query)
        assertTrue(reloaded.first().filtersJson.contains("Dublado"))
        assertEquals(entry.id, reloaded.first().id)
    }

    @Test
    fun bloco4_novelTrackersIsolationAndLocaleDisplayNames() {
        val ranobeDb = eu.kanade.tachiyomi.data.track.ranobedb.RanobeDb(102L)
        val novelList = eu.kanade.tachiyomi.data.track.novellist.NovelList(101L)
        val novelUpdates = eu.kanade.tachiyomi.data.track.novelupdates.NovelUpdates(100L)
        assertTrue(ranobeDb.supportsNovelOnly)
        assertTrue(novelList.supportsNovelOnly)
        assertTrue(novelUpdates.supportsNovelOnly)
        assertFalse(ranobeDb.supportsAnime)
        assertFalse(novelList.supportsAnime)
        assertFalse(novelUpdates.supportsAnime)

        // Verify novel-only tracker filtering rule: Manga & Anime exclude supportsNovelOnly, Novel includes all
        val all = listOf(ranobeDb, novelList, novelUpdates)
        val mangaAllowed = all.filter { !it.supportsNovelOnly }
        val animeAllowed = all.filter { it.supportsAnime && !it.supportsNovelOnly }
        val novelAllowed = all.filter { true }
        assertTrue(mangaAllowed.isEmpty())
        assertTrue(animeAllowed.isEmpty())
        assertEquals(3, novelAllowed.size)
    }
}
