package eu.kanade.translation

import eu.kanade.translation.memory.LearnedGlossaryStore
import eu.kanade.translation.memory.LearnedGlossaryTerm
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.memory.TranslationGlossary
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.presentation.SyllableBreaker
import eu.kanade.translation.recognizer.ConnectedBubblePartitioner
import eu.kanade.translation.recognizer.MegaOcrConsensus
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.PaddleTextBlockMapper
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.ConnectedBubbleSentenceLinker
import eu.kanade.translation.translator.MegaTranslator
import eu.kanade.translation.translator.MyMemoryTranslator
import eu.kanade.translation.translator.TextTranslator
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TranslationFailureCategory
import eu.kanade.translation.translator.TranslationProviderException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.runBlocking
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertNotEquals
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class Phase1TranslationEvolutionUnitTest {

    @Test
    fun `valley-locked pinch ignores wider outer dome of second bubble`() {
        val spans = IntArray(100) { row ->
            when {
                row < 35 -> 60
                row in 35..45 -> 24 + kotlin.math.abs(row - 40) * 2
                row in 46..75 -> 90 - kotlin.math.abs(row - 60) * 2
                else -> 30
            }
        }
        val pinch = ConnectedBubblePartitioner.scanValleyLockedPinch(
            spans = spans,
            startCoord = 20,
            limitCoord = 95,
            step = 1,
            ownLobeMax = 60,
        )
        assertEquals(40, pinch)
    }

    @Test
    fun `2d distance watershed separates curved neck and 3 connected lobes cleanly`() {
        val w = 120
        val h = 120
        val mask = BooleanArray(w * h)
        fun fillCircle(cx: Int, cy: Int, r: Int) {
            for (y in 0 until h) {
                for (x in 0 until w) {
                    val dx = x - cx
                    val dy = y - cy
                    if (dx * dx + dy * dy <= r * r) {
                        mask[y * w + x] = true
                    }
                }
            }
        }
        fillCircle(30, 30, 26)
        fillCircle(82, 34, 24)
        fillCircle(58, 86, 26)
        for (x in 48..66) for (y in 28..35) mask[y * w + x] = true
        for (y in 48..68) for (x in 38..48) mask[y * w + x] = true

        val workMask = mask.copyOf()
        val ownSeeds = listOf(intArrayOf(18, 18, 42, 42))
        val peerClusters = listOf(
            listOf(intArrayOf(70, 24, 94, 44)),
            listOf(intArrayOf(46, 76, 70, 96)),
        )

        val splitOk = ConnectedBubblePartitioner.partitionByDistanceWatershed(
            connected = workMask,
            w = w,
            h = h,
            ownBounds = ownSeeds,
            peerClusters = peerClusters,
            left = 0,
            top = 0,
        )
        assertTrue(splitOk)
        assertTrue(workMask[30 * w + 30], "Own lobe center must survive")
        assertFalse(workMask[34 * w + 82], "Right peer lobe must be carved out")
        assertFalse(workMask[86 * w + 58], "Bottom peer lobe must be carved out")
    }

    @Test
    fun `split sentence links across connected bubbles without merging geometry and redistributes proportionally`() = runBlocking {
        val b1 = TranslationBlock(
            text = "Even if the sky falls",
            width = 160f,
            height = 60f,
            x = 40f,
            y = 40f,
            symHeight = 16f,
            symWidth = 10f,
            angle = 0f,
            balloonDetected = true,
            backgroundColor = 0xffffffff.toInt(),
            balloonCompartmentId = 1,
            layoutRegion = TranslationRegion(30f, 30f, 180f, 90f),
        )
        val b2 = TranslationBlock(
            text = "we will never surrender!",
            width = 160f,
            height = 60f,
            x = 240f,
            y = 45f,
            symHeight = 16f,
            symWidth = 10f,
            angle = 0f,
            balloonDetected = true,
            backgroundColor = 0xffffffff.toInt(),
            balloonCompartmentId = 2,
            layoutRegion = TranslationRegion(230f, 30f, 180f, 90f),
        )
        val order = compareBy<TranslationBlock>({ it.y }, { it.x })
        ConnectedBubbleSentenceLinker.linkAdjacentSplitSentences(
            blocks = listOf(b1, b2),
            orderComparator = order,
            panelBarrier = { first, second -> first.balloonCompartmentId != second.balloonCompartmentId },
        )
        assertTrue(b1.linkedGroupId != null && b1.linkedGroupId == b2.linkedGroupId)

        var seenCombinedInput = ""
        val pageMap = mutableMapOf("001.jpg" to PageTranslation(mutableListOf(b1, b2), 500f, 500f))
        ConnectedBubbleSentenceLinker.translateWithLinkedContext(
            pages = pageMap,
            fromLang = TextRecognizerLanguage.ENGLISH,
            toLang = TextTranslatorLanguage.PORTUGUESE,
            context = ComicTranslationContext("Test", "Ch1"),
        ) { map, _ ->
            val joined = map.values.flatMap { it.blocks }.single()
            seenCombinedInput = joined.text
            joined.translation = "Mesmo que o céu caia, nós nunca vamos nos render!"
        }

        assertEquals("Even if the sky falls we will never surrender!", seenCombinedInput)
        assertTrue(b1.translation.isNotBlank() && b2.translation.isNotBlank())
        assertEquals(
            "Mesmo que o céu caia, nós nunca vamos nos render!",
            "${b1.translation} ${b2.translation}".replace(Regex("\\s+"), " ").trim(),
        )
        assertEquals(30f, b1.layoutRegion!!.x)
        assertEquals(230f, b2.layoutRegion!!.x)
    }

    @Test
    fun `paddle mapper normalizes CJK lookalike punctuation in English blocks`() {
        val normalized = PaddleTextBlockMapper.normalizeLatinLookalikes(
            text = "IーI CAN’T BELIEVE WHAT？",
            sourceLanguage = TextRecognizerLanguage.ENGLISH,
        )
        assertEquals("I-I CAN’T BELIEVE WHAT?", normalized)
    }

    @Test
    fun `mega ocr consensus deduplicates contained duplicates and sorts JA vertical RTL`() {
        val dupA = OcrTextBlock("早く逃げろ", 700f, 100f, 60f, 220f, 40f, 40f, 0f, 0.92f, sourceEngine = "paddle_v6")
        val dupB = OcrTextBlock("早く", 704f, 105f, 52f, 110f, 40f, 40f, 0f, 0.70f, sourceEngine = "mlkit")
        val leftColumn = OcrTextBlock("まだだ", 200f, 120f, 60f, 200f, 40f, 40f, 0f, 0.90f, sourceEngine = "paddle_v6")

        val merged = MegaOcrConsensus.deduplicateRegionBlocks(
            listOf(dupB, leftColumn, dupA),
            TextRecognizerLanguage.JAPANESE,
        )
        assertEquals(2, merged.size)
        assertEquals("早く逃げろ", merged[0].text)
        assertEquals("まだだ", merged[1].text)
    }

    @Test
    fun `mymemory 429 triggers circuit breaker without stalling follow up requests`() {
        MyMemoryTranslator.resetCircuitBreakerForTest()
        val calls = AtomicInteger(0)
        val client = OkHttpClient.Builder()
            .addInterceptor { chain ->
                calls.incrementAndGet()
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(429)
                    .message("Too Many Requests")
                    .header("Retry-After", "120")
                    .body("too many".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
            .build()
        try {
            var firstErr: TranslationProviderException? = null
            try {
                runBlocking {
                    MyMemoryTranslator.translateText(
                        text = "hello",
                        sl = "en",
                        tl = "pt-BR",
                        okHttpClient = client,
                        endpointUrl = "https://example.invalid/get",
                    )
                }
            } catch (e: TranslationProviderException) {
                firstErr = e
            }
            assertEquals(429, firstErr?.statusCode)
            assertEquals(1, calls.get())

            var secondErr: TranslationProviderException? = null
            try {
                runBlocking {
                    MyMemoryTranslator.translateText(
                        text = "world",
                        sl = "en",
                        tl = "pt-BR",
                        okHttpClient = client,
                        endpointUrl = "https://example.invalid/get",
                    )
                }
            } catch (e: TranslationProviderException) {
                secondErr = e
            }
            assertEquals(TranslationFailureCategory.QUOTA_EXHAUSTED, secondErr?.category)
            assertEquals(1, calls.get())
        } finally {
            MyMemoryTranslator.resetCircuitBreakerForTest()
        }
    }

    @Test
    fun `mega translator uses learned glossary and isolates cache tier`(@TempDir tempDir: File) = runBlocking {
        val prefs = InMemoryPhase1PrefStore()
        LearnedGlossaryStore.directoryOverride = tempDir
        try {
            val ctx = ComicTranslationContext(
                mangaTitle = "Tower Of Heroes",
                chapterName = "Ch 1",
                sourceLanguage = TextRecognizerLanguage.ENGLISH.code,
                targetLanguage = TextTranslatorLanguage.PORTUGUESE.code,
            )
            LearnedGlossaryStore.learn(
                context = ctx,
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
                incoming = listOf(LearnedGlossaryTerm(src = "Kaelen", dst = "Kaelen", origin = LearnedGlossaryTerm.ORIGIN_LLM)),
            )

            TranslationCache.put(
                context = ctx,
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
                source = "Kaelen, run!",
                target = "Caio, corre!",
                preferenceStore = prefs,
                engineTier = "std",
            )

            val fakeGoogle = object : TextTranslator {
                override val fromLang = TextRecognizerLanguage.ENGLISH
                override val toLang = TextTranslatorLanguage.PORTUGUESE
                override suspend fun translate(pages: MutableMap<String, PageTranslation>, context: ComicTranslationContext) {
                    pages.values.flatMap { it.blocks }.forEach { b ->
                        val prepared = TranslationGlossary.prepare(b.text, context, prefs)
                        b.translation = if (prepared.protectedTerms.isNotEmpty()) {
                            "${prepared.protectedTerms.first().token}, corra!"
                        } else {
                            "Desconhecido, corra!"
                        }
                        b.translation = TranslationGlossary.resolve(prepared, b.translation, context, prefs)
                    }
                }
                override fun close() = Unit
            }

            val mega = MegaTranslator(
                fromLang = TextRecognizerLanguage.ENGLISH,
                toLang = TextTranslatorLanguage.PORTUGUESE,
                onlineConsentGranted = true,
                cachePrefStoreProvider = { prefs },
                isOnlineFn = { true },
                googleFactory = { _, _ -> fakeGoogle },
                myMemoryFactory = { _, _ -> fakeGoogle },
                mlKitFactory = { _, _, _ -> fakeGoogle },
            )
            val blk = TranslationBlock(
                text = "Kaelen, run!",
                width = 100f,
                height = 30f,
                x = 10f,
                y = 10f,
                symHeight = 12f,
                symWidth = 12f,
                angle = 0f,
            )
            val pages = mutableMapOf("001.jpg" to PageTranslation(mutableListOf(blk), 500f, 500f))
            mega.translate(pages, ctx)

            assertEquals("Kaelen, corra!", blk.translation)
            assertNotEquals("Caio, corre!", blk.translation)
        } finally {
            LearnedGlossaryStore.directoryOverride = null
        }
    }

    @Test
    fun `syllable breaker handles Portuguese hiatus and digraphs while skipping Arabic`() {
        val saudeBreaks = SyllableBreaker.breakPoints("saúde")
        assertTrue(2 in saudeBreaks, "Expected hiatus break between 'sa' and 'úde': $saudeBreaks")

        val trabalhoBreaks = SyllableBreaker.breakPoints("trabalho")
        assertFalse(trabalhoBreaks.contains(6), "Must not split 'lh' digraph: $trabalhoBreaks")

        assertTrue(SyllableBreaker.breakPoints("المفتاح").isEmpty())
    }
}

private class InMemoryPhase1PrefStore : PreferenceStore {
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
        override fun stateIn(scope: CoroutineScope): StateFlow<T> =
            flow.stateIn(scope, SharingStarted.Eagerly, get())
    }

    override fun getString(key: String, defaultValue: String) = pref(key, defaultValue)
    override fun getLong(key: String, defaultValue: Long) = pref(key, defaultValue)
    override fun getInt(key: String, defaultValue: Int) = pref(key, defaultValue)
    override fun getFloat(key: String, defaultValue: Float) = pref(key, defaultValue)
    override fun getBoolean(key: String, defaultValue: Boolean) = pref(key, defaultValue)
    override fun getStringSet(key: String, defaultValue: Set<String>) = pref(key, defaultValue)
    override fun <T> getObjectFromString(key: String, defaultValue: T, serializer: (T) -> String, deserializer: (String) -> T) =
        pref(key, defaultValue)
    override fun <T> getObjectFromInt(key: String, defaultValue: T, serializer: (T) -> Int, deserializer: (Int) -> T) =
        pref(key, defaultValue)
    override fun <T> getObjectSetFromStringSet(key: String, defaultValue: Set<T>, serializer: (T) -> String, deserializer: (String) -> T?) =
        pref(key, defaultValue)
    override fun getAll(): Map<String, *> = map
}
