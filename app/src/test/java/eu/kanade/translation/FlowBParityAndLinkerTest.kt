package eu.kanade.translation

import android.content.Context
import eu.kanade.translation.live.LiveTranslationCache
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.memory.TranslationMemoryEntry
import eu.kanade.translation.memory.TranslationMemoryEntryType
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.recognizer.ConnectedBubblePartitioner
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.ConnectedBubbleSentenceLinker
import eu.kanade.translation.translator.MegaTranslator
import eu.kanade.translation.translator.SeriesProperNounProtector
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TranslationQualityGuard
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.test.runTest
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNull
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.io.ByteArrayInputStream
import java.nio.file.Path
import java.util.concurrent.ConcurrentHashMap

class FlowBParityAndLinkerTest {

    private fun block(
        text: String,
        x: Float = 20f,
        y: Float = 20f,
        linkedGroupId: Int? = null,
        linkedGroupOrder: Int = 0,
    ) = TranslationBlock(
        text = text,
        width = 140f,
        height = 50f,
        x = x,
        y = y,
        symHeight = 14f,
        symWidth = 9f,
        angle = 0f,
        linkedGroupId = linkedGroupId,
        linkedGroupOrder = linkedGroupOrder,
    )

    @Test
    fun `linked sentence linker isolates same linkedGroupId across multiple pages`() = runTest {
        val p1b1 = block("Hello", x = 40f, y = 40f, linkedGroupId = 1, linkedGroupOrder = 0)
        val p1b2 = block("world!", x = 220f, y = 40f, linkedGroupId = 1, linkedGroupOrder = 1)
        val p2b1 = block("Good", x = 40f, y = 40f, linkedGroupId = 1, linkedGroupOrder = 0)
        val p2b2 = block("night!", x = 220f, y = 40f, linkedGroupId = 1, linkedGroupOrder = 1)

        val pages = linkedMapOf(
            "001.jpg" to PageTranslation(mutableListOf(p1b1, p1b2), 800f, 1200f),
            "002.jpg" to PageTranslation(mutableListOf(p2b1, p2b2), 800f, 1200f),
        )
        val ctx = ComicTranslationContext("TestWork", "Ch 1")

        ConnectedBubbleSentenceLinker.translateWithLinkedContext(
            pages = pages,
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
            context = ctx,
        ) { map, _ ->
            for ((_, page) in map) {
                for (blk in page.blocks) {
                    blk.translation = when (blk.text.trim()) {
                        "Hello world!" -> "Olá mundo!"
                        "Good night!" -> "Boa noite!"
                        else -> "UNEXPECTED:${blk.text}"
                    }
                }
            }
        }

        val p1Joined = "${p1b1.translation} ${p1b2.translation}".trim()
        val p2Joined = "${p2b1.translation} ${p2b2.translation}".trim()
        assertEquals("Olá mundo!", p1Joined)
        assertEquals("Boa noite!", p2Joined)
        assertTrue(p1b1.translation.isNotBlank() && p1b2.translation.isNotBlank())
        assertTrue(p2b1.translation.isNotBlank() && p2b2.translation.isNotBlank())
    }

    @Test
    fun `translation cache remove without explicit tier clears both std and mega scopes`() {
        val store = ParityTestPrefStore()
        val ctx = ComicTranslationContext("ParityManga", "Ch 05")
        TranslationCache.clearForContext(ctx, store)

        TranslationCache.put(
            context = ctx,
            fromLang = TextRecognizerLanguage.JAPANESE,
            toLang = TextTranslatorLanguage.PORTUGUESE,
            source = "バカ",
            target = "Idiota",
            preferenceStore = store,
            engineTier = "std",
        )
        TranslationCache.put(
            context = ctx,
            fromLang = TextRecognizerLanguage.JAPANESE,
            toLang = TextTranslatorLanguage.PORTUGUESE,
            source = "バカ",
            target = "Seu idiota",
            preferenceStore = store,
            engineTier = "mega",
        )

        assertEquals(
            "Idiota",
            TranslationCache.get(ctx, TextRecognizerLanguage.JAPANESE, TextTranslatorLanguage.PORTUGUESE, "バカ", store, "std"),
        )
        assertEquals(
            "Seu idiota",
            TranslationCache.get(ctx, TextRecognizerLanguage.JAPANESE, TextTranslatorLanguage.PORTUGUESE, "バカ", store, "mega"),
        )

        TranslationCache.remove(ctx, TextRecognizerLanguage.JAPANESE, TextTranslatorLanguage.PORTUGUESE, "バカ", store)

        assertNull(
            TranslationCache.get(ctx, TextRecognizerLanguage.JAPANESE, TextTranslatorLanguage.PORTUGUESE, "バカ", store, "std"),
        )
        assertNull(
            TranslationCache.get(ctx, TextRecognizerLanguage.JAPANESE, TextTranslatorLanguage.PORTUGUESE, "バカ", store, "mega"),
        )
    }

    @Test
    fun `live translation cache only reuses v2 hashed entries and rejects stale v1 entries`(
        @TempDir tempDir: Path,
    ) {
        val appContext = mockk<Context>(relaxed = true) {
            every { cacheDir } returns tempDir.toFile()
        }
        val cacheFile = LiveTranslationCache.file(
            context = appContext,
            chapterId = 9001L,
            from = TextRecognizerLanguage.ENGLISH,
            to = TextTranslatorLanguage.PORTUGUESE,
        )
        val digest = LiveTranslationCache.computeSha256Hex { ByteArrayInputStream("img-bytes".toByteArray()) }!!
        val staleV1 = PageTranslation(
            blocks = mutableListOf(block("Old").apply { translation = "Antigo" }),
            imgWidth = 800f,
            imgHeight = 1200f,
            imageSha256 = null,
            pipelineVersion = 1,
        )
        val validV2 = PageTranslation(
            blocks = mutableListOf(block("Fresh").apply { translation = "Novo" }),
            imgWidth = 800f,
            imgHeight = 1200f,
            imageSha256 = digest,
            pipelineVersion = LiveTranslationCache.CURRENT_PIPELINE_VERSION,
        )

        LiveTranslationCache.writeAtomic(
            json = cacheFile,
            snapshot = mapOf("0" to staleV1, "1" to validV2),
            totalPages = 2,
        )

        val reusable = LiveTranslationCache.loadReusablePages(
            context = appContext,
            chapterId = 9001L,
            from = TextRecognizerLanguage.ENGLISH,
            to = TextTranslatorLanguage.PORTUGUESE,
        )

        assertFalse(reusable.containsKey(0))
        assertTrue(reusable.containsKey(1))
        assertEquals(digest, reusable[1]?.imageSha256)
    }

    @Test
    fun `filterPinchedPeerClusters ignores stacked lines inside single convex oval and keeps pinched double bubble`() {
        val w = 140
        val h = 140
        // Case 1: Single convex speech oval containing 2 stacked horizontal lines -> ZERO pinched peer clusters
        val convex = BooleanArray(w * h) { true }
        val line1 = listOf(intArrayOf(25, 28, 115, 52))
        val line2Cluster = listOf(listOf(intArrayOf(25, 62, 115, 86)))
        val singleOvalPeers = ConnectedBubblePartitioner.filterPinchedPeerClusters(
            connected = convex,
            w = w,
            h = h,
            left = 0,
            top = 0,
            ownBounds = line1,
            peerClusters = line2Cluster,
        )
        assertTrue(singleOvalPeers.isEmpty(), "Stacked lines in convex oval must not be split: $singleOvalPeers")

        // Case 2: Pinched figure-8 double bubble (wide top lobe, narrow waist y=62..74, wide bottom lobe)
        val pinched = BooleanArray(w * h)
        for (y in 0 until h) {
            val halfSpan = when {
                y in 60..76 -> 16
                y in 10..130 -> 58
                else -> 0
            }
            for (x in (70 - halfSpan).coerceAtLeast(0) until (70 + halfSpan).coerceAtMost(w)) {
                pinched[y * w + x] = true
            }
        }
        val topLobeSeed = listOf(intArrayOf(35, 22, 105, 48))
        val botLobeCluster = listOf(listOf(intArrayOf(35, 92, 105, 118)))
        val pinchedPeers = ConnectedBubblePartitioner.filterPinchedPeerClusters(
            connected = pinched,
            w = w,
            h = h,
            left = 0,
            top = 0,
            ownBounds = topLobeSeed,
            peerClusters = botLobeCluster,
        )
        assertEquals(1, pinchedPeers.size, "Pinched figure-8 lobes must stay separate")

        // Case 3: Walled compartment separation inside connected component
        val walled = BooleanArray(w * h) { true }
        for (y in 64..66) for (x in 0 until w) walled[y * w + x] = false
        val walledPeers = ConnectedBubblePartitioner.filterPinchedPeerClusters(
            connected = walled,
            w = w,
            h = h,
            left = 0,
            top = 0,
            ownBounds = topLobeSeed,
            peerClusters = botLobeCluster,
        )
        assertEquals(1, walledPeers.size, "Walled compartments must stay separate")
    }

    @Test
    fun `normalizeAllCapsEnglishForMt normalizes comic uppercase while keeping pronouns and acronyms`() {
        assertEquals(
            "I need a concrete goal for her to make things easier in the future.",
            MegaTranslator.normalizeAllCapsEnglishForMt("I NEED A CONCRETE GOAL FOR HER TO MAKE THINGS EASIER IN THE FUTURE."),
        )
        assertEquals(
            "In reality, they massacre them all...",
            MegaTranslator.normalizeAllCapsEnglishForMt("IN REALITY, THEY MASSACRE THEM ALL..."),
        )
        assertEquals(
            "I'm an NPC with NOXTERM0001ZXQ and 100 HP!",
            MegaTranslator.normalizeAllCapsEnglishForMt("I'M AN NPC WITH NOXTERM0001ZXQ AND 100 HP!"),
        )
    }

    @Test
    fun `translation quality guard flags partial English leakage into Portuguese`() {
        assertTrue(
            TranslationQualityGuard.shouldRetry(
                sourceText = "IN REALITY, THEY MASSACRE THEM ALL...",
                translatedText = "NA REALIDADE, ELES MASSACRAM THEM ALL...",
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
            ),
        )
        assertTrue(
            TranslationQualityGuard.shouldRetry(
                sourceText = "I NEED A CONCRETE GOAL FOR HER TO MAKE THINGS EASIER IN THE FUTURE.",
                translatedText = "PRECISO DE UM OBJETIVO CONCRETO FOR HER TO MAKE THINGS EASIER IN THE FUTURE.",
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
            ),
        )
        assertFalse(
            TranslationQualityGuard.shouldRetry(
                sourceText = "I NEED A CONCRETE GOAL FOR HER TO MAKE THINGS EASIER IN THE FUTURE.",
                translatedText = "Eu preciso de um objetivo concreto para ela para facilitar as coisas no futuro.",
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
            ),
        )
    }

    @Test
    fun `isLikelySoundEffect filters elongated non-balloon SFX while keeping dialogue inside balloons`() {
        val nonBalloonSfx = block("Hyoo...", x = 300f, y = 400f).copy(
            balloonDetected = false,
            angle = -10f,
        )
        assertTrue(ChapterTranslator.isLikelySoundEffect(nonBalloonSfx, pageWidth = 1000, pageHeight = 1400))

        val diagonalSfx = block("Fwoosh", x = 300f, y = 400f).copy(
            balloonDetected = false,
            angle = 12f,
        )
        assertTrue(ChapterTranslator.isLikelySoundEffect(diagonalSfx, pageWidth = 1000, pageHeight = 1400))

        val insideBalloon = block("Whoa...", x = 300f, y = 400f).copy(
            balloonDetected = true,
            angle = 0f,
        )
        assertFalse(ChapterTranslator.isLikelySoundEffect(insideBalloon, pageWidth = 1000, pageHeight = 1400))
    }

    @Test
    fun `TranslationGlossary resolve restores MT mutated noxim0000zxq placeholder`() {
        val entries = listOf(
            TranslationMemoryEntry(
                source = "Nicks",
                target = "Nicks",
                type = TranslationMemoryEntryType.TERM,
                isProtected = true,
            ),
        )
        val prepared = TranslationGlossary.prepare("Second son Nicks", entries)
        assertEquals(
            "segundo filho Nicks",
            TranslationGlossary.resolve(prepared, "segundo filho noxim0000zxq", entries),
        )
        assertEquals(
            "Nicks passiva",
            TranslationGlossary.resolve(prepared, "Noxim0000zXQ passiva", entries),
        )
    }

    @Test
    fun `SeriesProperNounProtector ignores common capitalized RPG and kinship words`() {
        val extracted = SeriesProperNounProtector.extractRecurringNames(
            sourceTexts = listOf(
                "He used his Skill and Daddy gave Athanasia a Sword.",
                "Another Skill level up for Athanasia and Leon in the Kingdom.",
                "She called Leon while Daddy and Nicks waited.",
                "It was Nicks who Made the Skill book.",
            ),
            fromLang = TextRecognizerLanguage.ENGLISH,
        ).map { it.src.lowercase() }

        assertFalse("skill" in extracted)
        assertFalse("daddy" in extracted)
        assertFalse("made" in extracted)
        assertFalse("kingdom" in extracted)
        assertTrue("athanasia" in extracted)
        assertTrue("leon" in extracted)
        assertTrue("nicks" in extracted)
    }

    @Test
    fun `TranslationQualityGuard retries short English dialogue echoes and leaked placeholders`() {
        assertTrue(
            TranslationQualityGuard.shouldRetry(
                sourceText = "Hey, bro.",
                translatedText = "Hey, bro.",
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
            ),
        )
        assertTrue(
            TranslationQualityGuard.shouldRetry(
                sourceText = "WAIT...",
                translatedText = "WAIT...",
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
            ),
        )
        assertTrue(
            TranslationQualityGuard.shouldRetry(
                sourceText = "Second son Nicks",
                translatedText = "segundo sono noxim0000zxq",
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
            ),
        )
    }

    @Test
    fun `TranslationRecoveryPolicy keeps tall balloon dialogue and ASCII ellipsis cues`() {
        val tallBalloon = block("You were using \"boku\" too...", x = 329f, y = 978f).copy(
            width = 48f,
            height = 90f,
            balloonDetected = true,
            backgroundColor = -1,
            layoutRegion = TranslationRegion(328f, 948f, 55f, 151f),
        )
        assertTrue(TranslationRecoveryPolicy.isTranslatable(tallBalloon))

        val ellipsisCue = block("ME...", x = 120f, y = 400f).copy(
            width = 40f,
            height = 24f,
            balloonDetected = false,
            backgroundColor = -1,
            layoutRegion = TranslationRegion(120f, 400f, 40f, 24f),
        )
        assertTrue(TranslationRecoveryPolicy.isTranslatable(ellipsisCue))

        val narrowNonBalloonStrip = block("ab", x = 4f, y = 100f).copy(
            width = 12f,
            height = 200f,
            balloonDetected = false,
            backgroundColor = null,
            layoutRegion = TranslationRegion(4f, 100f, 12f, 200f),
        )
        assertFalse(TranslationRecoveryPolicy.isTranslatable(narrowNonBalloonStrip))
    }
}

private class ParityTestPrefStore : PreferenceStore {
    private val map = ConcurrentHashMap<String, Any?>()

    @Suppress("UNCHECKED_CAST")
    private fun <T> pref(key: String, defaultValue: T): Preference<T> = object : Preference<T> {
        private val flow = MutableStateFlow((map[key] as? T) ?: defaultValue)
        override fun key(): String = key
        override fun get(): T = (map[key] as? T) ?: defaultValue
        override fun set(value: T) {
            map[key] = value
            flow.value = value
        }
        override fun isSet(): Boolean = map.containsKey(key)
        override fun delete() {
            map.remove(key)
            flow.value = defaultValue
        }
        override fun defaultValue(): T = defaultValue
        override fun changes(): Flow<T> = flow
        override fun stateIn(scope: CoroutineScope): StateFlow<T> = flow.stateIn(scope, SharingStarted.Eagerly, get())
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
