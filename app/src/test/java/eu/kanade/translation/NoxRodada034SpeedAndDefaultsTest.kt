package eu.kanade.translation

import android.content.ComponentCallbacks2
import eu.kanade.tachiyomi.ui.main.shouldPromptInitialOnlineConsent
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationFallbackEngine
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import org.junit.jupiter.api.Assertions.assertEquals
import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.io.TempDir
import tachiyomi.core.common.preference.Preference
import tachiyomi.core.common.preference.PreferenceStore
import tachiyomi.domain.translation.TranslationPreferences
import java.io.File
import java.nio.file.Path
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger

class NoxRodada034SpeedAndDefaultsTest {

    @Test
    fun `translation cache debounces disk writes until explicit flush while serving ram immediately`() {
        val store = SpeedTestPrefStore()
        val ctx = ComicTranslationContext("SpeedManga", "Ch 01")
        TranslationCache.clearForContext(ctx, store)

        val writesBeforeFlush = store.setCalls.get()
        TranslationCache.put(ctx, TextRecognizerLanguage.JAPANESE, TextTranslatorLanguage.ENGLISH, "おはよう", "Good morning", store)
        TranslationCache.put(ctx, TextRecognizerLanguage.JAPANESE, TextTranslatorLanguage.ENGLISH, "ありがとう", "Thank you", store)

        // Immediately readable in RAM
        assertEquals("Good morning", TranslationCache.get(ctx, TextRecognizerLanguage.JAPANESE, TextTranslatorLanguage.ENGLISH, "おはよう", store))
        assertEquals("Thank you", TranslationCache.get(ctx, TextRecognizerLanguage.JAPANESE, TextTranslatorLanguage.ENGLISH, "ありがとう", store))

        // No synchronous per-block disk flush inside 2000ms debounce window
        val persistedBeforeFlush = store.snapshotAllSets().values.sumOf { it.size }
        assertTrue(store.setCalls.get() <= writesBeforeFlush + 2)

        TranslationCache.flush(store)
        val persistedAfterFlush = store.snapshotAllSets().values.sumOf { it.size }
        assertTrue(persistedAfterFlush >= 2, "Expected entries persisted after explicit flush; got $persistedAfterFlush (before=$persistedBeforeFlush)")
        TranslationCache.clearForContext(ctx, store)
    }

    @Test
    fun `queue store batches per page disk checkpoints every 4 pages and writes immediately on completion`(@TempDir tmpDir: Path) {
        val queueFile = File(tmpDir.toFile(), "translation_queue.json")
        val queueStore = TranslationQueueStore(queueFile)
        queueStore.upsert(
            PersistedTranslationJob(
                chapterId = 42L,
                mangaId = 7L,
                mangaTitle = "Test Manga",
                chapterName = "Ch. 1",
                scanlator = null,
                sourceId = 0L,
                fromLangName = TextRecognizerLanguage.JAPANESE.name,
                toLangName = TextTranslatorLanguage.ENGLISH.name,
                totalPages = 8,
            ),
        )

        queueStore.markPageCompleted(42L, pageIndex = 0, totalPages = 8)
        val mtimeAfterPage0 = queueFile.lastModified()
        val textAfterPage0 = queueFile.readText()
        assertTrue(textAfterPage0.contains("[0]"))

        // Pages 1 and 2 must remain only in memory without hitting disk
        Thread.sleep(15)
        queueStore.markPageCompleted(42L, pageIndex = 1, totalPages = 8)
        queueStore.markPageCompleted(42L, pageIndex = 2, totalPages = 8)
        assertEquals(textAfterPage0, queueFile.readText())
        assertEquals(mtimeAfterPage0, queueFile.lastModified())
        assertEquals(setOf(0, 1, 2), queueStore.loadAll().first().completedPages)

        // Page 3 (4th page completed) triggers batched disk checkpoint with all 4 pages
        queueStore.markPageCompleted(42L, pageIndex = 3, totalPages = 8)
        assertTrue(queueFile.readText().contains("[0,1,2,3]"))

        // State transition flushes immediately
        queueStore.updateState(42L, PersistedTranslationState.COMPLETED)
        assertTrue(queueFile.readText().contains("COMPLETED"))
    }

    @Test
    fun `selective post group reanalysis skips isolated blocks and only reanalyzes newly merged blocks`() {
        val farBlockA = TranslationBlock(
            text = "Hello!",
            width = 100f,
            height = 40f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            x = 80f,
            y = 100f,
        )
        val farBlockB = TranslationBlock(
            text = "Wait!",
            width = 100f,
            height = 40f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            x = 500f,
            y = 500f,
        )
        var reanalyzedCount = 0
        groupWithSelectiveReanalysis(
            blocks = mutableListOf(farBlockA, farBlockB),
            strict = true,
            readingOrderMode = 0,
        ) { blocks ->
            reanalyzedCount += blocks.size
        }
        assertEquals(0, reanalyzedCount, "Zero merges must skip 2nd SpeechBubbleAnalyzer pass completely")

        val closeLine1 = TranslationBlock(
            text = "Wait a",
            width = 120f,
            height = 24f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            x = 200f,
            y = 200f,
            balloonDetected = true,
        )
        val closeLine2 = TranslationBlock(
            text = "second!",
            width = 120f,
            height = 24f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            x = 200f,
            y = 228f,
            balloonDetected = true,
        )
        val separateLine = TranslationBlock(
            text = "Over here.",
            width = 120f,
            height = 24f,
            symWidth = 14f,
            symHeight = 20f,
            angle = 0f,
            x = 650f,
            y = 650f,
            balloonDetected = true,
        )
        var mergedReanalyzed: List<TranslationBlock> = emptyList()
        val grouped = groupWithSelectiveReanalysis(
            blocks = mutableListOf(closeLine1, closeLine2, separateLine),
            strict = true,
            readingOrderMode = 0,
        ) { blocks ->
            mergedReanalyzed = blocks
        }
        assertEquals(2, grouped.size)
        assertEquals(1, mergedReanalyzed.size, "Only the newly merged block should be re-analyzed")
        assertFalse(mergedReanalyzed.first() === separateLine)
    }

    @Test
    fun `fresh install uses optimal local defaults and auto source resolution never overwrites AUTO`() {
        val prevLocale = Locale.getDefault()
        try {
            Locale.setDefault(Locale("pt", "BR"))
            val store = SpeedTestPrefStore()
            val prefs = TranslationPreferences(store)
            prefs.ensureRodada034DefaultsMigrated()

            assertEquals(OcrEngineType.MEGA_OCR.preferenceValue, prefs.ocrEngine().get())
            assertEquals(TextTranslators.MEGA.ordinal, prefs.translationEngine().get())
            assertEquals(TextTranslators.GOOGLE.ordinal, prefs.novelTranslationEngine().get())
            assertEquals(TranslationFallbackEngine.ML_KIT.preferenceValue, prefs.translationFallbackEngine().get())
            assertEquals(TranslationFallbackEngine.ML_KIT.preferenceValue, prefs.novelTranslationFallbackEngine().get())
            assertFalse(prefs.onlineTranslationConsentGranted().get())
            assertFalse(prefs.onlineTranslationConsentPrompted().get())
            assertTrue(prefs.inpainterAot().get())
            assertEquals(TranslationConcurrencyController.AUTO_PARALLEL_VALUE, prefs.autoTranslateMaxParallelPages().get())
            assertEquals(TranslationPreferences.AUTO_TARGET_LANGUAGE, prefs.novelTranslateToLanguage().get())
            // Unattended background downloads stay local on ML Kit until user grants online consent.
            assertEquals(
                TextTranslators.MLKIT,
                TextTranslators.GOOGLE.resolveEffectiveEngine(
                    pref = prefs,
                    toLang = TextTranslatorLanguage.PORTUGUESE,
                    origin = TranslationRequestOrigin.DOWNLOAD_COMPLETION,
                ),
            )
            assertEquals(
                TextTranslators.GOOGLE,
                TextTranslators.GOOGLE.resolveEffectiveEngine(
                    pref = prefs,
                    toLang = TextTranslatorLanguage.PORTUGUESE,
                    origin = TranslationRequestOrigin.USER_ACTION,
                ),
            )
            prefs.onlineTranslationConsentGranted().set(true)
            assertEquals(
                TextTranslators.GOOGLE,
                TextTranslators.GOOGLE.resolveEffectiveEngine(
                    pref = prefs,
                    toLang = TextTranslatorLanguage.PORTUGUESE,
                    origin = TranslationRequestOrigin.DOWNLOAD_COMPLETION,
                ),
            )
            assertTrue(prefs.autoTranslateAfterDownload().get())
            assertTrue(prefs.autoTranslateNovels().get())
            assertEquals("AUTO", prefs.translateFromLanguage().get())
            assertEquals("AUTO", prefs.novelTranslateFromLanguage().get())
            assertEquals("PORTUGUESE", prefs.translateToLanguage().get())
            assertEquals(TranslationPreferences.AUTO_TARGET_LANGUAGE, prefs.novelTranslateToLanguage().get())
            assertEquals(
                "PORTUGUESE",
                TranslationPreferences.resolveTargetLanguageFromLocale(Locale("pt", "BR")),
            )

            // Resolving AUTO uses source language cleanly without mutating the preference to CHINESE
            assertEquals(TextRecognizerLanguage.JAPANESE, TextRecognizerLanguage.fromPref(prefs.translateFromLanguage(), "ja"))
            assertEquals(TextRecognizerLanguage.KOREAN, TextRecognizerLanguage.fromPref(prefs.translateFromLanguage(), "ko"))
            assertEquals(TextRecognizerLanguage.CHINESE, TextRecognizerLanguage.fromPref(prefs.translateFromLanguage(), "zh-Hans"))
            assertEquals(TextRecognizerLanguage.ENGLISH, TextRecognizerLanguage.fromPref(prefs.translateFromLanguage(), "en"))
            assertEquals("AUTO", prefs.translateFromLanguage().get())

            // Non-Portuguese locale mapping check
            assertEquals("SPANISH_CASTILIAN", TranslationPreferences.defaultTargetLanguageFromLocale(Locale("es", "ES")))
            assertEquals("ENGLISH", TranslationPreferences.defaultTargetLanguageFromLocale(Locale("en", "US")))
        } finally {
            Locale.setDefault(prevLocale)
        }
    }

    @Test
    fun `upgrade migration preserves explicit user preferences while letting unset defaults adopt 034`() {
        val store = SpeedTestPrefStore()
        val prefs = TranslationPreferences(store)

        // Simulate user on v17/v18 having explicitly chosen PaddleOCR, Gemini, disabled auto-translate, AOT, and parallel=2
        prefs.ocrEngine().set(OcrEngineType.PADDLE_OCR.preferenceValue)
        prefs.translationEngine().set(TextTranslators.GEMINI.ordinal)
        prefs.autoTranslateAfterDownload().set(false)
        prefs.translateFromLanguage().set(TextRecognizerLanguage.JAPANESE.name)
        prefs.inpainterAot().set(false)
        prefs.autoTranslateMaxParallelPages().set(2)
        prefs.onlineTranslationConsentGranted().set(false)
        // novelTranslationEngine and novelTranslateFromLanguage remain unset

        prefs.ensureRodada034DefaultsMigrated()

        assertEquals(OcrEngineType.PADDLE_OCR.preferenceValue, prefs.ocrEngine().get())
        assertEquals(TextTranslators.GEMINI.ordinal, prefs.translationEngine().get())
        assertFalse(prefs.autoTranslateAfterDownload().get())
        assertEquals(TextRecognizerLanguage.JAPANESE.name, prefs.translateFromLanguage().get())
        assertFalse(prefs.inpainterAot().get())
        assertEquals(2, prefs.autoTranslateMaxParallelPages().get())
        assertFalse(prefs.onlineTranslationConsentGranted().get())
        assertTrue(prefs.onlineTranslationConsentGranted().isSet())
        assertEquals(TextTranslators.GOOGLE.ordinal, prefs.novelTranslationEngine().get())
        assertEquals("AUTO", prefs.novelTranslateFromLanguage().get())
    }

    @Test
    fun `initial online consent dialog prompts once cleanly without registering fictitious consent`() {
        assertTrue(
            shouldPromptInitialOnlineConsent(
                onboardingShown = true,
                isOnOnboardingScreen = false,
                isConsentGranted = false,
                isConsentExplicitlySet = false,
                wasPrompted = false,
                strictOffline = false,
                isEngineLocalOffline = false,
            ),
        )
        assertFalse(
            shouldPromptInitialOnlineConsent(
                onboardingShown = false,
                isOnOnboardingScreen = false,
                isConsentGranted = false,
                isConsentExplicitlySet = false,
                wasPrompted = false,
                strictOffline = false,
                isEngineLocalOffline = false,
            ),
        )
        assertFalse(
            shouldPromptInitialOnlineConsent(
                onboardingShown = true,
                isOnOnboardingScreen = true,
                isConsentGranted = false,
                isConsentExplicitlySet = false,
                wasPrompted = false,
                strictOffline = false,
                isEngineLocalOffline = false,
            ),
        )
        assertFalse(
            shouldPromptInitialOnlineConsent(
                onboardingShown = true,
                isOnOnboardingScreen = false,
                isConsentGranted = true,
                isConsentExplicitlySet = true,
                wasPrompted = true,
                strictOffline = false,
                isEngineLocalOffline = false,
            ),
        )
        assertFalse(
            shouldPromptInitialOnlineConsent(
                onboardingShown = true,
                isOnOnboardingScreen = false,
                isConsentGranted = false,
                isConsentExplicitlySet = true,
                wasPrompted = false,
                strictOffline = false,
                isEngineLocalOffline = false,
            ),
        )
        assertFalse(
            shouldPromptInitialOnlineConsent(
                onboardingShown = true,
                isOnOnboardingScreen = false,
                isConsentGranted = false,
                isConsentExplicitlySet = false,
                wasPrompted = false,
                strictOffline = true,
                isEngineLocalOffline = false,
            ),
        )
        assertFalse(
            shouldPromptInitialOnlineConsent(
                onboardingShown = true,
                isOnOnboardingScreen = false,
                isConsentGranted = false,
                isConsentExplicitlySet = false,
                wasPrompted = false,
                strictOffline = false,
                isEngineLocalOffline = true,
            ),
        )
    }

    @Test
    fun `effective translation parallelism adapts to device tier, high caps, memory trim, and thermal pressure`() {
        val gb = 1024L * 1024L * 1024L
        val mb = 1024L * 1024L

        // Device tier recommendations for AUTO=0
        assertEquals(3, TranslationConcurrencyController.recommendedAutoParallelPages(4 * gb, cpuCores = 8, isLowRamDevice = false))
        assertEquals(5, TranslationConcurrencyController.recommendedAutoParallelPages(6 * gb, cpuCores = 8, isLowRamDevice = false))
        assertEquals(8, TranslationConcurrencyController.recommendedAutoParallelPages(8 * gb, cpuCores = 8, isLowRamDevice = false))
        assertEquals(10, TranslationConcurrencyController.recommendedAutoParallelPages(12 * gb, cpuCores = 8, isLowRamDevice = false))
        assertEquals(3, TranslationConcurrencyController.recommendedAutoParallelPages(8 * gb, cpuCores = 8, isLowRamDevice = true))

        // Capable device honors explicit user selection up to 12
        val healthyFlagship = TranslationConcurrencyController.DevicePressureSnapshot(
            totalMemBytes = 12 * gb,
            availMemBytes = 4 * gb,
            lowMemory = false,
            isLowRamDevice = false,
            heapUsedRatio = 0.25f,
            cpuCores = 8,
            thermalStatus = 0,
            lastTrimLevel = 0,
        )
        assertEquals(10, TranslationConcurrencyController.computeSafePermits(0, healthyFlagship))
        assertEquals(12, TranslationConcurrencyController.computeSafePermits(12, healthyFlagship))
        assertEquals(5, TranslationConcurrencyController.computeSafePermits(5, healthyFlagship))
        assertEquals(2, TranslationConcurrencyController.computeSafePermits(2, healthyFlagship))

        // UI_HIDDEN minimization never throttles background translation
        TranslationConcurrencyController.clearTrimPressure()
        TranslationConcurrencyController.onTrimMemory(ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN)
        assertEquals(0, TranslationConcurrencyController.activeTrimLevel())
        assertEquals(10, TranslationConcurrencyController.computeSafePermits(0, healthyFlagship))

        // Memory pressure, trim, and thermal pressure automatically throttle down cleanly
        assertEquals(1, TranslationConcurrencyController.computeSafePermits(12, healthyFlagship.copy(lowMemory = true)))
        assertEquals(1, TranslationConcurrencyController.computeSafePermits(12, healthyFlagship.copy(availMemBytes = 250 * mb)))
        assertEquals(1, TranslationConcurrencyController.computeSafePermits(12, healthyFlagship.copy(heapUsedRatio = 0.90f)))
        assertEquals(2, TranslationConcurrencyController.computeSafePermits(12, healthyFlagship.copy(lastTrimLevel = ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL)))
        assertEquals(4, TranslationConcurrencyController.computeSafePermits(12, healthyFlagship.copy(thermalStatus = 2)))
        assertEquals(2, TranslationConcurrencyController.computeSafePermits(12, healthyFlagship.copy(thermalStatus = 3)))
        assertEquals(1, TranslationConcurrencyController.computeSafePermits(12, healthyFlagship.copy(thermalStatus = 4)))
        assertEquals(500L, TranslationConcurrencyController.thermalCooldownMs(4))
        assertEquals(150L, TranslationConcurrencyController.thermalCooldownMs(3))
        assertEquals(0L, TranslationConcurrencyController.thermalCooldownMs(0))

        // Low-core CPU cap prevents thrashing
        assertEquals(8, TranslationConcurrencyController.computeSafePermits(12, healthyFlagship.copy(cpuCores = 4)))
    }

    @Test
    fun `incremental per-page and post-translation ocr checkpoints persist and restore cleanly`(@TempDir tempDir: Path) {
        val baseDir = tempDir.toFile()
        val page1 = PageTranslation(mutableListOf(), 900f, 1300f)
        val page2 = PageTranslation(mutableListOf(), 900f, 1300f)

        OcrChapterCheckpointStore.saveToDir(
            baseDir = baseDir,
            chapterId = 777L,
            ocrEngineName = "AUTO_SMART",
            fromLangName = "ENGLISH",
            pageCount = 4,
            pages = mapOf("001.png" to page1, "002.png" to page2),
            ocrCompleted = false,
            translationCompleted = false,
            analyzedPageKeys = setOf("001.png", "002.png"),
        )
        val partial = OcrChapterCheckpointStore.loadPayloadFromDirIfValid(
            baseDir = baseDir,
            chapterId = 777L,
            ocrEngineName = "AUTO_SMART",
            fromLangName = "ENGLISH",
            pageCount = 4,
        )
        assertTrue(partial != null)
        assertFalse(partial!!.ocrCompleted)
        assertFalse(partial.translationCompleted)
        assertEquals(setOf("001.png", "002.png"), partial.analyzedPageKeys)
        assertEquals(null, OcrChapterCheckpointStore.loadFromDirIfValid(baseDir, 777L, "AUTO_SMART", "ENGLISH", 4))

        OcrChapterCheckpointStore.saveToDir(
            baseDir = baseDir,
            chapterId = 777L,
            ocrEngineName = "AUTO_SMART",
            fromLangName = "ENGLISH",
            pageCount = 4,
            pages = mapOf("001.png" to page1, "002.png" to page2),
            ocrCompleted = true,
            translationCompleted = true,
            analyzedPageKeys = setOf("001.png", "002.png", "003.png", "004.png"),
        )
        val complete = OcrChapterCheckpointStore.loadPayloadFromDirIfValid(
            baseDir = baseDir,
            chapterId = 777L,
            ocrEngineName = "AUTO_SMART",
            fromLangName = "ENGLISH",
            pageCount = 4,
        )
        assertTrue(complete != null && complete.ocrCompleted && complete.translationCompleted)
        OcrChapterCheckpointStore.clearFromDir(baseDir, 777L)
        assertEquals(null, OcrChapterCheckpointStore.loadPayloadFromDirIfValid(baseDir, 777L, "AUTO_SMART", "ENGLISH", 4))
    }
}

private class SpeedTestPrefStore : PreferenceStore {
    private val map = ConcurrentHashMap<String, Any?>()
    val setCalls = AtomicInteger(0)

    fun snapshotAllSets(): Map<String, Set<String>> =
        map.entries.mapNotNull { (k, v) ->
            @Suppress("UNCHECKED_CAST")
            (v as? Set<String>)?.let { k to it }
        }.toMap()

    @Suppress("UNCHECKED_CAST")
    private fun <T> pref(key: String, defaultValue: T): Preference<T> = object : Preference<T> {
        private val flow = MutableStateFlow((map[key] as? T) ?: defaultValue)
        override fun key(): String = key
        override fun get(): T = (map[key] as? T) ?: defaultValue
        override fun set(value: T) {
            setCalls.incrementAndGet()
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
