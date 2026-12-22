package eu.kanade.translation

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.Build
import com.hippo.unifile.UniFile
import eu.kanade.tachiyomi.animesource.AnimeSource
import eu.kanade.tachiyomi.data.download.DownloadProvider
import eu.kanade.tachiyomi.source.INovelSource
import eu.kanade.tachiyomi.source.model.SChapter
import eu.kanade.tachiyomi.util.lang.compareToCaseInsensitiveNaturalOrder
import eu.kanade.tachiyomi.util.system.toast
import eu.kanade.translation.data.RenderedPageEntry
import eu.kanade.translation.data.RenderedPageState
import eu.kanade.translation.data.TranslatedChapterManifest
import eu.kanade.translation.data.TranslatedChapterStore
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.data.TranslationProvider
import eu.kanade.translation.detection.AotInpaintClient
import eu.kanade.translation.detection.AotInpaintResult
import eu.kanade.translation.detection.AotPageInpainter
import eu.kanade.translation.detection.DbnetNotification
import eu.kanade.translation.detection.ServerPatchComposer
import eu.kanade.translation.live.LivePageResult
import eu.kanade.translation.live.LivePageStitcher
import eu.kanade.translation.live.LiveRefinement
import eu.kanade.translation.live.LiveTranslationCache
import eu.kanade.translation.memory.AniListGlossarySeeder
import eu.kanade.translation.memory.TranslationCache
import eu.kanade.translation.model.CURRENT_TRANSLATION_GEOMETRY_VERSION
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.Translation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.TranslationBlockGrouper
import eu.kanade.translation.model.TranslationLayoutCollisionResolver
import eu.kanade.translation.model.TranslationPageFontNormalizer
import eu.kanade.translation.model.TranslationProgress
import eu.kanade.translation.model.TranslationRecoveryPolicy
import eu.kanade.translation.model.TranslationRegion
import eu.kanade.translation.model.TranslationStage
import eu.kanade.translation.model.movedBy
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.model.sourceRegion
import eu.kanade.translation.model.withReliableSourceMetrics
import eu.kanade.translation.presentation.TranslatedPageRenderer
import eu.kanade.translation.recognizer.BlankRowSampler
import eu.kanade.translation.recognizer.OcrBalloon
import eu.kanade.translation.recognizer.BalloonInteriorInkRescuer
import eu.kanade.translation.recognizer.BubblePopDetector
import eu.kanade.translation.recognizer.MlKitOcrEngine
import eu.kanade.translation.recognizer.OcrEngineFactory
import eu.kanade.translation.recognizer.OcrEngineManager
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.OcrImage
import eu.kanade.translation.recognizer.OcrModelManager
import eu.kanade.translation.recognizer.OcrPage
import eu.kanade.translation.recognizer.OcrTextBlock
import eu.kanade.translation.recognizer.ServerBalloonGeometry
import eu.kanade.translation.recognizer.SpeechBubbleAnalyzer
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.recognizer.WebtoonBubbleAnalysisPlanner
import eu.kanade.translation.recognizer.YoloBubbleDetector
import eu.kanade.translation.recognizer.online.PcServerConnection
import eu.kanade.translation.recognizer.online.PcServerOcrEngine
import eu.kanade.translation.translator.ComicTranslationContext
import eu.kanade.translation.translator.ConnectedBubbleSentenceLinker
import eu.kanade.translation.translator.TextTranslator
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.translation.translator.TextTranslators
import eu.kanade.translation.translator.TranslationFailureCategory
import eu.kanade.translation.translator.TranslationProviderException
import tachiyomi.i18n.at.error_paddle_ocr_english_only
import tachiyomi.i18n.at.error_mlkit_language_unsupported
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.transformLatest
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.encodeToStream
import logcat.LogPriority
import mihon.core.archive.archiveReader
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.launchUI
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.chapter.model.Chapter
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationPreferences
import tachiyomi.i18n.at.ATMR
import tachiyomi.source.local.LocalSource
import tachiyomi.source.local.io.Format
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.coroutineContext

internal data class TextTranslatorConfiguration(
    val primaryEngine: Int,
    val fallbackEngine: Int,
    val fromLang: TextRecognizerLanguage,
    val toLang: TextTranslatorLanguage,
    val model: String,
    val apiKey: String,
    val temperature: String,
    val maxOutputTokens: String,
    val deepLApiKey: String,
    val strictOfflineMode: Boolean,
) {
    companion object {
        fun from(
            preferences: TranslationPreferences,
            fromLang: TextRecognizerLanguage,
            toLang: TextTranslatorLanguage,
        ): TextTranslatorConfiguration {
            val primaryEngine = preferences.translationEngine().get()
            val llmProvider = TextTranslators.entries.getOrNull(primaryEngine)?.llmProvider
            llmProvider?.let(preferences::migrateLegacyLlmSettings)
            return TextTranslatorConfiguration(
                primaryEngine = primaryEngine,
                fallbackEngine = preferences.translationFallbackEngine().get(),
                fromLang = fromLang,
                toLang = toLang,
                model = llmProvider?.let { preferences.llmModel(it).get() }.orEmpty(),
                apiKey = llmProvider?.let { preferences.llmApiKey(it).get() }.orEmpty(),
                temperature = preferences.translationEngineTemperature().get(),
                maxOutputTokens = preferences.translationEngineMaxOutputTokens().get(),
                deepLApiKey = preferences.deepLApiKey().get(),
                strictOfflineMode = runCatching { preferences.translationStrictOfflineMode().get() }
                    .getOrDefault(false),
            )
        }
    }
}

data class ChapterStageTimings(
    val scenario: String,
    val ocrEngine: String,
    val translatorEngine: String,
    val pagesCount: Int,
    val translatedPagesCount: Int,
    val totalBlocksCount: Int,
    val translatableBlocksCount: Int,
    val inpaintedBlocksCount: Int,
    val outputBytes: Long,
    val ocrInitMs: Long,
    val ocrRecognizeMs: Long,
    val bubbleAnalysisMs: Long,
    val queueAndCacheIoMs: Long,
    val textTranslationMs: Long,
    val groupingAndLayoutMs: Long,
    val inpaintAotMs: Long,
    val inpaintOpenCvMs: Long,
    val fileWriteMs: Long,
    val totalChapterMs: Long,
)

class ChapterTranslator(
    private val context: Context,
    private val provider: TranslationProvider,
    private val downloadProvider: DownloadProvider = Injekt.get(),
    private val sourceManager: SourceManager = Injekt.get(),
    private val translationPreferences: TranslationPreferences = Injekt.get(),
    private val fileMutex: Mutex = Mutex(),
    private val onChapterCompleted: ((Manga, Chapter, Boolean) -> Unit)? = null,
) {

    private val _queueState = MutableStateFlow<List<Translation>>(emptyList())
    val queueState = _queueState.asStateFlow()

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    private var translationJob: Job? = null

    private val notifier = TranslationNotifier(context)
    private val renderedStore = TranslatedChapterStore(context)
    private val sessionLock = Any()
    private val queueLock = Any()
    private var completedChaptersInSession = 0
    private var totalChaptersInSession = 0

    val isRunning: Boolean
        get() = translationJob?.isActive == true

    @Volatile
    var isPaused: Boolean = false

    private val ocrEngineManager = OcrEngineManager { type, language ->
        eu.kanade.translation.detection.createExperimentalDbnetOcrEngine(
            context,
            OcrEngineFactory.create(context, type, language),
            enabled = { translationPreferences.dbnetExperimental().get() },
        )
    }

    suspend fun prewarmOcrEngine(
        ocrType: OcrEngineType,
        fromLang: TextRecognizerLanguage,
    ) {
        runCatching { ocrEngineManager.prewarm(ocrType, fromLang) }
    }
    private val aotInpaintClient = AotInpaintClient(context)
    private val bubblePopDetector = BubblePopDetector(context)
    private val yoloBubbleDetector = YoloBubbleDetector(context)
    private val interiorRescueMutex = Mutex()
    private var interiorRescueMlKit: MlKitOcrEngine? = null
    private var interiorRescueMlKitLang: TextRecognizerLanguage? = null
    private val activeInpaintJobs = AtomicInteger(0)
    private val translatorMutex = Mutex()
    private var textTranslator: TextTranslator? = null
    private var textTranslatorConfiguration: TextTranslatorConfiguration? = null
    private var textTranslatorOrigin: TranslationRequestOrigin? = null
    private var textTranslatorConsent: Boolean? = null

    private suspend fun ensureTextTranslator(
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        origin: TranslationRequestOrigin = TranslationRequestOrigin.USER_ACTION,
    ): TextTranslator = translatorMutex.withLock {
        val configuration = TextTranslatorConfiguration.from(
            preferences = translationPreferences,
            fromLang = fromLang,
            toLang = toLang,
        )
        val consent = runCatching { translationPreferences.onlineTranslationConsentGranted().get() }.getOrDefault(false)
        if (textTranslator == null ||
            textTranslatorConfiguration != configuration ||
            textTranslatorOrigin != origin ||
            textTranslatorConsent != consent
        ) {
            withContext(Dispatchers.IO) { textTranslator?.close() }
            textTranslator = TextTranslators.fromPref(translationPreferences.translationEngine())
                .build(translationPreferences, fromLang, toLang, origin)
            textTranslatorConfiguration = configuration
            textTranslatorOrigin = origin
            textTranslatorConsent = consent
        }
        requireNotNull(textTranslator)
    }

    private fun startGlossarySeeding(
        mangaTitle: String,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
    ): Job? = runCatching {
        if (!AniListGlossarySeeder.isNetworkAllowed(translationPreferences)) return@runCatching null
        val engine = TextTranslators.fromPref(translationPreferences.translationEngine())
        if (engine !in GLOSSARY_LLM_ENGINES && engine != TextTranslators.MEGA) return@runCatching null
        AniListGlossarySeeder.seedInBackground(mangaTitle, fromLang, toLang, translationPreferences)
    }.getOrNull()

    private val queueStore = TranslationQueueStore(java.io.File(context.filesDir, "translation_queue.json"))
    private val autoResumeAttemptsByChapter = ConcurrentHashMap<Long, Int>()
    private val queueWakeSignal = MutableStateFlow(0L)

    fun getPersistedQueueJobs(): List<PersistedTranslationJob> = queueStore.loadAll()

    fun getPersistedJobOrNull(chapterId: Long): PersistedTranslationJob? = queueStore.findJob(chapterId)

    fun start(): Boolean {
        if (isRunning || queueState.value.isEmpty()) return false
        val now = System.currentTimeMillis()
        val runnable = queueState.value.filter { translation ->
            translation.status != Translation.State.TRANSLATED &&
                !isWaitingForFutureResume(translation, now)
        }
        runnable.forEach {
            if (it.status != Translation.State.QUEUE) it.status = Translation.State.QUEUE
            if (it.progress.stage == TranslationStage.PAUSED ||
                it.progress.stage == TranslationStage.FAILED ||
                it.progress.stage == TranslationStage.IDLE ||
                (it.progress.stage == TranslationStage.WAITING_TRANSLATOR && (it.progress.resumeAtMs ?: 0L) <= now) ||
                (it.progress.stage == TranslationStage.WAITING_NETWORK && (it.progress.resumeAtMs ?: 0L) <= now)
            ) {
                it.updateProgress(
                    stage = TranslationStage.QUEUED,
                    completedPages = it.progress.completedPages,
                    totalPages = it.progress.totalPages,
                    progressPercent = it.progress.progressPercent,
                )
            }
        }
        isPaused = false
        if (runnable.isNotEmpty()) {
            launchTranslatorJob()
        }
        return runnable.isNotEmpty()
    }

    fun resumeChapterNow(chapterId: Long): Boolean {
        val target = queueState.value.find { it.chapter.id == chapterId } ?: return false
        autoResumeAttemptsByChapter.remove(chapterId)
        target.status = Translation.State.QUEUE
        target.updateProgress(
            stage = TranslationStage.QUEUED,
            completedPages = target.progress.completedPages,
            totalPages = target.progress.totalPages,
            progressPercent = target.progress.progressPercent,
            resumeAtMs = null,
            detailMessage = null,
        )
        queueStore.updateProgress(
            chapterId = chapterId,
            state = PersistedTranslationState.PENDING,
            resumeAtMs = null,
            errorMessage = null,
            forceFlush = true,
        )
        if (isRunning) {
            queueWakeSignal.value++
            return true
        }
        return start()
    }

    fun stop(reason: String? = null) {
        cancelTranslatorJob()
        queueState.value.filter { it.status == Translation.State.TRANSLATING }.forEach {
            it.status = Translation.State.ERROR
            it.updateProgress(
                stage = TranslationStage.FAILED,
                detailMessage = reason ?: it.progress.detailMessage,
            )
            queueStore.updateProgress(
                chapterId = it.chapter.id,
                state = PersistedTranslationState.FAILED,
                progressPercent = it.progress.progressPercent,
                errorMessage = reason,
            )
        }
        if (reason == null || !isPaused) releaseOcrEngineAsync()
        if (reason != null) return
        isPaused = false
    }

    internal fun stopOnSystemInterruption() {
        cancelTranslatorJob()
        queueState.value.filter { it.status == Translation.State.TRANSLATING }.forEach {
            it.status = Translation.State.QUEUE
            it.updateProgress(
                stage = TranslationStage.QUEUED,
                completedPages = it.progress.completedPages,
                totalPages = it.progress.totalPages,
                progressPercent = it.progress.progressPercent,
                resumeAtMs = null,
            )
            queueStore.updateProgress(
                chapterId = it.chapter.id,
                state = PersistedTranslationState.PENDING,
                completedStagePages = it.progress.completedPages,
                totalPages = it.progress.totalPages,
                progressPercent = it.progress.progressPercent,
                resumeAtMs = null,
                errorMessage = null,
            )
        }
        TranslationCache.flush()
        if (!isRunning) releaseOcrEngineAsync()
    }

    fun pause() {
        cancelTranslatorJob()
        queueState.value.filter { it.status == Translation.State.TRANSLATING }.forEach {
            it.status = Translation.State.QUEUE
            it.updateProgress(stage = TranslationStage.PAUSED)
            queueStore.updateProgress(
                chapterId = it.chapter.id,
                state = PersistedTranslationState.PAUSED,
                completedStagePages = it.progress.completedPages,
                totalPages = it.progress.totalPages,
                progressPercent = it.progress.progressPercent,
            )
        }
        isPaused = true
        TranslationCache.flush()
        releaseOcrEngineAsync()
    }

    internal fun trimMemory(level: Int) {
        if (level == android.content.ComponentCallbacks2.TRIM_MEMORY_UI_HIDDEN) {
            if (!isRunning) {
                ocrEngineManager.releaseAsyncOnMemoryPressure(scope)
            }
            return
        }
        TranslationConcurrencyController.onTrimMemory(level)
        if (level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_LOW) {
            TranslationCache.flush()
            if (!isRunning || level >= android.content.ComponentCallbacks2.TRIM_MEMORY_RUNNING_CRITICAL) {
                ocrEngineManager.releaseAsyncOnMemoryPressure(scope)
            }
        }
    }

    fun hasNonPausedResumableJobs(): Boolean {
        val inMemory = queueState.value.any {
            it.status != Translation.State.TRANSLATED &&
                it.status != Translation.State.ERROR &&
                it.progress.stage != TranslationStage.PAUSED
        }
        if (inMemory) return true
        return queueStore.resumableJobs().any { it.state != PersistedTranslationState.PAUSED }
    }

    fun wakeWaitingNetworkJobs(): Boolean {
        var woke = false
        queueState.value.forEach { pending ->
            if (pending.status == Translation.State.QUEUE &&
                pending.progress.stage == TranslationStage.WAITING_NETWORK
            ) {
                autoResumeAttemptsByChapter.remove(pending.chapter.id)
                pending.updateProgress(
                    stage = TranslationStage.QUEUED,
                    completedPages = pending.progress.completedPages,
                    totalPages = pending.progress.totalPages,
                    progressPercent = pending.progress.progressPercent,
                    resumeAtMs = null,
                    detailMessage = null,
                )
                queueStore.updateProgress(
                    chapterId = pending.chapter.id,
                    state = PersistedTranslationState.PENDING,
                    resumeAtMs = null,
                    errorMessage = null,
                    forceFlush = false,
                )
                woke = true
            }
        }
        if (woke) queueWakeSignal.value++
        return woke
    }

    suspend fun restorePersistedQueue(): Int = withContext(Dispatchers.IO) {
        val persisted = queueStore.resumableJobs()
        if (persisted.isEmpty()) return@withContext 0
        val getManga = Injekt.get<tachiyomi.domain.manga.interactor.GetManga>()
        val getChapter = Injekt.get<tachiyomi.domain.chapter.interactor.GetChapter>()
        var restored = 0
        persisted.forEach { job ->
            if (queueState.value.any { it.chapter.id == job.chapterId }) return@forEach
            val manga = getManga.await(job.mangaId)
            val chapter = getChapter.await(job.chapterId)
            val source = sourceManager.get(job.sourceId)
            if (manga == null || chapter == null || source == null) {
                queueStore.remove(job.chapterId)
                return@forEach
            }
            if (provider.findTranslationFile(chapter.name, chapter.scanlator, manga.title, source) != null) {
                queueStore.remove(job.chapterId)
                OcrChapterCheckpointStore.clear(context, job.chapterId)
                return@forEach
            }
            val fromLang = runCatching { TextRecognizerLanguage.valueOf(job.fromLangName) }
                .getOrDefault(TextRecognizerLanguage.ENGLISH)
            val toLang = runCatching { TextTranslatorLanguage.valueOf(job.toLangName) }
                .getOrDefault(TextTranslatorLanguage.PORTUGUESE)
            val origin = runCatching { TranslationRequestOrigin.valueOf(job.origin) }
                .getOrDefault(TranslationRequestOrigin.USER_ACTION)
            val restoredStage = when (job.state) {
                PersistedTranslationState.PENDING -> TranslationStage.QUEUED
                PersistedTranslationState.EXTRACTING_OCR -> TranslationStage.RECOGNIZING_TEXT
                PersistedTranslationState.TRANSLATING -> TranslationStage.TRANSLATING
                PersistedTranslationState.RENDERING -> TranslationStage.APPLYING_TRANSLATION
                PersistedTranslationState.FINALIZING -> TranslationStage.FINALIZING
                PersistedTranslationState.WAITING_NETWORK -> TranslationStage.WAITING_NETWORK
                PersistedTranslationState.WAITING_TRANSLATOR -> TranslationStage.WAITING_TRANSLATOR
                PersistedTranslationState.PAUSED -> TranslationStage.PAUSED
                PersistedTranslationState.FAILED -> TranslationStage.FAILED
                PersistedTranslationState.COMPLETED -> TranslationStage.COMPLETED
                PersistedTranslationState.CANCELLED -> TranslationStage.IDLE
            }
            val item = Translation(source, manga, chapter, fromLang, toLang, origin).apply {
                status = Translation.State.QUEUE
                updateProgress(
                    stage = restoredStage,
                    completedPages = job.completedStagePages.coerceAtLeast(job.completedPages.size),
                    totalPages = job.totalPages,
                    progressPercent = job.progressPercent,
                    resumeAtMs = job.resumeAtMs,
                    detailMessage = job.errorMessage,
                )
            }
            _queueState.update { existing ->
                if (existing.any { it.chapter.id == job.chapterId }) existing else existing + item
            }
            restored++
        }
        restored
    }

    fun clearQueue() {
        cancelTranslatorJob()
        releaseOcrEngineAsync()
        internalClearQueue()
    }

    internal fun stageProgressDemoEntries(
        manga: Manga,
        source: eu.kanade.tachiyomi.source.Source,
        chapters: List<Chapter>,
        stageSpecs: List<Triple<Translation.State, TranslationStage, Triple<Int, Int, Long?>>>,
    ) {
        val fromLang = TextRecognizerLanguage.ENGLISH
        val toLang = TextTranslatorLanguage.PORTUGUESE
        val demoItems = mutableListOf<Translation>()
        chapters.zip(stageSpecs).forEach { (chapter, spec) ->
            val (state, stage, counts) = spec
            val (completed, total, resumeAt) = counts
            val pct = when (stage) {
                TranslationStage.COMPLETED -> 100
                TranslationStage.WAITING_TRANSLATOR,
                TranslationStage.WAITING_NETWORK,
                TranslationStage.PAUSED,
                -> TranslationProgress.computeOverallPercent(TranslationStage.TRANSLATING, completed, total)
                else -> TranslationProgress.computeOverallPercent(stage, completed, total)
            }
            val t = Translation(source, manga, chapter, fromLang, toLang).apply {
                status = state
                updateProgress(
                    stage = stage,
                    completedPages = completed,
                    totalPages = total,
                    progressPercent = pct,
                    resumeAtMs = resumeAt,
                )
            }
            val pState = when (stage) {
                TranslationStage.QUEUED -> PersistedTranslationState.PENDING
                TranslationStage.RECOGNIZING_TEXT -> PersistedTranslationState.EXTRACTING_OCR
                TranslationStage.TRANSLATING -> PersistedTranslationState.TRANSLATING
                TranslationStage.APPLYING_TRANSLATION -> PersistedTranslationState.RENDERING
                TranslationStage.FINALIZING -> PersistedTranslationState.FINALIZING
                TranslationStage.WAITING_TRANSLATOR -> PersistedTranslationState.WAITING_TRANSLATOR
                TranslationStage.WAITING_NETWORK -> PersistedTranslationState.WAITING_NETWORK
                TranslationStage.PAUSED -> PersistedTranslationState.PAUSED
                TranslationStage.COMPLETED -> PersistedTranslationState.COMPLETED
                TranslationStage.FAILED -> PersistedTranslationState.FAILED
                TranslationStage.IDLE -> PersistedTranslationState.CANCELLED
            }
            queueStore.upsert(
                PersistedTranslationJob(
                    chapterId = chapter.id,
                    mangaId = manga.id,
                    mangaTitle = manga.title,
                    chapterName = chapter.name,
                    scanlator = chapter.scanlator,
                    sourceId = source.id,
                    fromLangName = fromLang.name,
                    toLangName = toLang.name,
                    state = pState,
                    completedStagePages = completed,
                    totalPages = total,
                    progressPercent = pct,
                    resumeAtMs = resumeAt,
                ),
            )
            if (stage != TranslationStage.COMPLETED && stage != TranslationStage.IDLE) {
                demoItems += t
            }
        }
        val chapterIds = chapters.map { it.id }.toSet()
        _queueState.update { existing -> existing.filterNot { it.chapter.id in chapterIds } + demoItems }
    }

    private fun isWaitingForFutureResume(translation: Translation, nowMs: Long): Boolean {
        val stage = translation.progress.stage
        return when (stage) {
            TranslationStage.PAUSED -> true
            TranslationStage.WAITING_TRANSLATOR -> (translation.progress.resumeAtMs ?: Long.MAX_VALUE) > nowMs
            TranslationStage.WAITING_NETWORK -> (translation.progress.resumeAtMs ?: 0L) > nowMs
            else -> false
        }
    }

    private fun launchTranslatorJob() {
        if (isRunning) return
        translationJob = scope.launch {
            val activeTranslationFlow = combine(queueState, queueWakeSignal) { queue, _ -> queue }
                .transformLatest { queue ->
                    while (true) {
                        val now = System.currentTimeMillis()
                        val activeTranslations = queue.asSequence().filter {
                            it.status.value <= Translation.State.TRANSLATING.value &&
                                !isWaitingForFutureResume(it, now)
                        }
                            .groupBy { it.source.id }.toList().take(5).map { (_, translations) -> translations.first() }
                        emit(activeTranslations)
                        if (activeTranslations.isEmpty()) break
                        combine(activeTranslations.map(Translation::statusFlow)) { states ->
                            states.contains(Translation.State.ERROR) ||
                                activeTranslations.any { isWaitingForFutureResume(it, System.currentTimeMillis()) }
                        }
                            .filter { it }.first()
                    }
                }
                .distinctUntilChanged()
            supervisorScope {
                val translationJobs = mutableMapOf<Translation, Job>()
                activeTranslationFlow.collectLatest { activeTranslations ->
                    translationJobs.filter { it.key !in activeTranslations }.forEach { (download, job) ->
                        job.cancel()
                        translationJobs.remove(download)
                    }
                    activeTranslations.filter { it !in translationJobs }.forEach { translation ->
                        translationJobs[translation] = launchTranslationJob(translation)
                    }
                }
            }
        }
    }

    private fun CoroutineScope.launchTranslationJob(translation: Translation) = launchIO {
        try {
            translateChapter(translation)
            if (translation.status == Translation.State.TRANSLATED) {
                synchronized(sessionLock) { completedChaptersInSession++ }
                removeFromQueue(translation)
            }
            if (areAllTranslationsFinished()) stop()
        } catch (e: Throwable) {
            if (e is CancellationException) throw e
            logcat(LogPriority.ERROR, e)
            stop()
        }
    }

    private fun cancelTranslatorJob() {
        translationJob?.cancel()
        translationJob = null
    }

    fun queueChapter(
        manga: Manga,
        chapter: Chapter,
        origin: TranslationRequestOrigin = TranslationRequestOrigin.USER_ACTION,
    ) {
        val source = sourceManager.get(manga.source)
            ?.takeIf { it !is AnimeSource && it !is INovelSource }
            ?: return
        synchronized(queueLock) {
            if (provider.findTranslationFile(chapter.name, chapter.scanlator, manga.title, source) != null) return
            val existing = queueState.value.find { it.chapter.id == chapter.id }
            if (existing != null) {
                if (existing.status == Translation.State.ERROR) {
                    removeFromQueue(existing)
                } else {
                    return
                }
            }
            val fromLang = TextRecognizerLanguage.fromPref(
                translationPreferences.translateFromLanguage(),
                sourceLangCode = source.lang,
            )
            val toLang = TextTranslatorLanguage.fromPref(translationPreferences.translateToLanguage())
            val ocrType = OcrEngineType.fromPref(translationPreferences.ocrEngine())
            if (!ocrType.supports(fromLang)) {
                launchUI { context.toast(ATMR.strings.error_paddle_ocr_english_only) }
                return
            }
            val engine = TextTranslators.fromPref(translationPreferences.translationEngine())
            if (engine == TextTranslators.MLKIT && !TextTranslatorLanguage.mlkitSupportedLanguages().contains(toLang)) {
                launchUI { context.toast(ATMR.strings.error_mlkit_language_unsupported) }
                return
            }
            addToQueue(Translation(source, manga, chapter, fromLang, toLang, origin), origin)
        }
    }

    private fun resolveChapterPath(translation: Translation): UniFile? {
        downloadProvider.findChapterDir(
            translation.chapter.name,
            translation.chapter.scanlator,
            translation.chapter.url,
            translation.manga.title,
            translation.source,
        )?.let { return it }

        val localSource = translation.source as? LocalSource ?: return null
        val sChapter = SChapter.create().apply {
            url = translation.chapter.url
            name = translation.chapter.name
        }
        return runCatching {
            when (val format = localSource.getFormat(sChapter)) {
                is Format.Directory -> format.file
                is Format.Archive -> format.file
                is Format.Epub, is Format.Pdf -> null
            }
        }.getOrNull()
    }

    private suspend fun translateChapter(translation: Translation) {
        val pipelineStart = System.nanoTime()
        val selectedOcrType = OcrEngineType.fromPref(translationPreferences.ocrEngine())
        val strictOfflineMode = runCatching { translationPreferences.translationStrictOfflineMode().get() }.getOrDefault(false)
        val configuredPcUrl = runCatching { translationPreferences.ocrPcServerUrl().get().trim() }.getOrDefault("")
        val usePcServer = selectedOcrType == OcrEngineType.PC_SERVER && !strictOfflineMode && configuredPcUrl.isNotEmpty()
        val effectiveOcrType = if (selectedOcrType == OcrEngineType.PC_SERVER && !usePcServer) {
            OcrEngineType.MEGA_OCR
        } else {
            selectedOcrType
        }
        val bubbleDetectorCheckpointKey = when {
            OcrModelManager.isYoloBubbleInstalled(context) && OcrModelManager.isBubblePopInstalled(context) -> "BUBBLE_POP_YOLO"
            OcrModelManager.isYoloBubbleInstalled(context) -> "YOLO"
            OcrModelManager.isBubblePopInstalled(context) -> "BUBBLE_POP"
            else -> "GEOMETRY"
        }
        val ocrCheckpointEngineName = "${effectiveOcrType.name}_BALLOON_INSTANCE_V3_$bubbleDetectorCheckpointKey"
        var processedPages = 0
        var accumulatedOcrTimeMs = 0L
        translation.status = Translation.State.TRANSLATING
        translation.updateProgress(
            stage = TranslationStage.QUEUED,
            completedPages = 0,
            totalPages = 0,
            progressPercent = null,
        )
        var totalPageCount = 0
        try {
            val chapterNumber = synchronized(sessionLock) { completedChaptersInSession + 1 }
            notifier.onPreparing(translation.manga, translation.chapter.name, chapterNumber, currentSessionTotal())
            val translator = ensureTextTranslator(translation.fromLang, translation.toLang, translation.origin)
            val glossarySeedJob = startGlossarySeeding(translation.manga.title, translation.fromLang, translation.toLang)
            val strictOcrGrouping = effectiveOcrType == OcrEngineType.PADDLE_OCR ||
                effectiveOcrType == OcrEngineType.AUTO_SMART ||
                effectiveOcrType == OcrEngineType.MEGA_OCR ||
                effectiveOcrType == OcrEngineType.PC_SERVER
            val readingOrderMode = runCatching { translationPreferences.ocrReadingOrderMode().get() }.getOrDefault(0)
            if (usePcServer) {
                PcServerConnection.readingDirection = when (readingOrderMode) {
                    1 -> "rtl"
                    2 -> "ltr"
                    else -> null
                }
            }
            val translationMangaDir = provider.getMangaDir(translation.manga.title, translation.source)
            val saveFile = provider.getTranslationFileName(translation.chapter.name, translation.chapter.scanlator)
            val chapterPath = resolveChapterPath(translation)
                ?: error("O capítulo original não foi encontrado para tradução.")

            val pages = mutableMapOf<String, PageTranslation>()
            val serverBalloonsByPage = ConcurrentHashMap<String, List<OcrBalloon>>()
            val panelBarriersByPage = ConcurrentHashMap<String, MutableSet<Pair<String, String>>>()
            val analyzedKeys = Collections.synchronizedSet(mutableSetOf<String>())
            val chapterPages = getChapterPages(chapterPath)
            totalPageCount = chapterPages.pages.size
            val configuredParallel = runCatching {
                translationPreferences.autoTranslateMaxParallelPages().get()
            }.getOrDefault(TranslationConcurrencyController.AUTO_PARALLEL_VALUE)
            val initialSnapshot = TranslationConcurrencyController.captureSnapshot(context)
            val initialEffectiveParallel = resolveEffectiveParallelPages(configuredParallel, initialSnapshot)
            logcat(LogPriority.DEBUG) {
                "[NoxTranslation] effectiveParallelPages=$initialEffectiveParallel " +
                    "(configured=$configuredParallel, availMb=${initialSnapshot.availMemBytes / (1024L * 1024L)}, " +
                    "cores=${initialSnapshot.cpuCores}, thermal=${initialSnapshot.thermalStatus}, lowMem=${initialSnapshot.lowMemory})"
            }
            var inpaintedBlocksTotal = 0
            var accumulatedInpaintTimeMs = 0L

            chapterPages.use {
                val reusedLivePageKeys = HashSet<String>()
                val cachedCheckpoint = OcrChapterCheckpointStore.loadPartialIfValid(
                    context = context,
                    chapterId = translation.chapter.id,
                    ocrEngineName = ocrCheckpointEngineName,
                    fromLangName = translation.fromLang.name,
                    pageCount = totalPageCount,
                )
                if (cachedCheckpoint != null && cachedCheckpoint.ocrCompleted) {
                    pages.putAll(cachedCheckpoint.pages)
                    analyzedKeys.addAll(
                        cachedCheckpoint.analyzedPageKeys.ifEmpty { cachedCheckpoint.pages.keys },
                    )
                    processedPages = totalPageCount
                    translation.updateProgress(
                        stage = if (cachedCheckpoint.translationCompleted) {
                            TranslationStage.APPLYING_TRANSLATION
                        } else {
                            TranslationStage.TRANSLATING
                        },
                        completedPages = if (cachedCheckpoint.translationCompleted) totalPageCount else 0,
                        totalPages = totalPageCount,
                        progressPercent = if (cachedCheckpoint.translationCompleted) 78 else 45,
                    )
                    queueStore.updateProgress(
                        chapterId = translation.chapter.id,
                        state = if (cachedCheckpoint.translationCompleted) {
                            PersistedTranslationState.RENDERING
                        } else {
                            PersistedTranslationState.TRANSLATING
                        },
                        completedStagePages = if (cachedCheckpoint.translationCompleted) totalPageCount else 0,
                        totalPages = totalPageCount,
                        progressPercent = if (cachedCheckpoint.translationCompleted) 78 else 45,
                        resumeAtMs = null,
                    )
                } else {
                    if (cachedCheckpoint != null) {
                        pages.putAll(cachedCheckpoint.pages)
                        analyzedKeys.addAll(
                            cachedCheckpoint.analyzedPageKeys.ifEmpty { cachedCheckpoint.pages.keys },
                        )
                        processedPages = analyzedKeys.size.coerceIn(0, totalPageCount)
                    }
                    // Reuse valid live-translated pages (awaiting any in-flight live page first so work is never duplicated).
                    val expectedLiveSig = LiveTranslationCache.computePipelineSignature(context, translationPreferences)
                    val reusableLive = LiveTranslationCache.loadReusablePages(
                        context = context,
                        chapterId = translation.chapter.id,
                        from = translation.fromLang,
                        to = translation.toLang,
                        minPipelineVersion = LiveTranslationCache.CURRENT_PIPELINE_VERSION,
                        expectedSignature = expectedLiveSig,
                    )
                    chapterPages.pages.forEachIndexed { idx, (fileName, streamFn) ->
                        if (fileName !in analyzedKeys) {
                            val inFlight = eu.kanade.translation.live.LiveTranslationInFlightRegistry.activeDeferred(
                                chapterId = translation.chapter.id,
                                pageIndex = idx,
                                from = translation.fromLang,
                                to = translation.toLang,
                            )
                            val cachedLive = if (inFlight != null) {
                                runCatching { inFlight.await() }.getOrNull() ?: reusableLive[idx]
                            } else {
                                reusableLive[idx]
                            }
                            if (cachedLive != null && cachedLive.blocks.isNotEmpty()) {
                                val pageSha = LiveTranslationCache.computeSha256Hex(streamFn)
                                val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                                runCatching { streamFn().use { BitmapFactory.decodeStream(it, null, opts) } }
                                val sigOk = cachedLive.pipelineSignature.isNullOrBlank() ||
                                    cachedLive.pipelineSignature == expectedLiveSig
                                if (pageSha != null &&
                                    sigOk &&
                                    cachedLive.imageSha256 == pageSha &&
                                    opts.outWidth > 0 && opts.outHeight > 0 &&
                                    kotlin.math.abs(opts.outWidth - cachedLive.imgWidth) <= 2f &&
                                    kotlin.math.abs(opts.outHeight - cachedLive.imgHeight) <= 2f
                                ) {
                                    pages[fileName] = cachedLive.copy(blocks = cachedLive.blocks.toMutableList())
                                    analyzedKeys.add(fileName)
                                    reusedLivePageKeys.add(fileName)
                                    processedPages++
                                }
                            }
                        }
                    }
                    translation.updateProgress(
                        stage = TranslationStage.RECOGNIZING_TEXT,
                        completedPages = processedPages,
                        totalPages = totalPageCount,
                    )
                    val pageScratchDir = File(context.cacheDir, "nox-ocr-pages-${translation.chapter.id}").apply {
                        deleteRecursively()
                        mkdirs()
                    }
                    val permitPool = TranslationConcurrencyController.AdaptivePermitPool {
                        resolveEffectiveParallelPages(
                            configuredParallel,
                            TranslationConcurrencyController.captureSnapshot(context),
                        )
                    }
                    val pagesLock = Any()
                    val pcServerEngine = if (usePcServer) {
                        PcServerOcrEngine(context, translation.fromLang, translationPreferences) {
                            eu.kanade.translation.detection.createExperimentalDbnetOcrEngine(
                                context = context,
                                existing = OcrEngineFactory.create(context, OcrEngineType.MEGA_OCR, translation.fromLang),
                                enabled = { translationPreferences.dbnetExperimental().get() },
                            )
                        }
                    } else {
                        null
                    }
                    val newlyAnalyzedCount = AtomicInteger(0)
                    var ocrFinishedCleanly = false
                    try {
                        val analyzedResults = withContext(Dispatchers.IO) {
                            queueStore.updateProgress(
                                chapterId = translation.chapter.id,
                                state = PersistedTranslationState.EXTRACTING_OCR,
                                completedStagePages = processedPages,
                                totalPages = totalPageCount,
                                progressPercent = translation.progress.progressPercent,
                            )
                            val analysisJobs = ArrayList<kotlinx.coroutines.Deferred<Pair<String, PageTranslation?>>>(totalPageCount)
                            supervisorScope {
                                val pcInFlight = HashMap<Int, kotlinx.coroutines.Deferred<OcrPage>>()
                                suspend fun pcServerOcr(engine: PcServerOcrEngine, index: Int): OcrPage {
                                    val last = minOf(index + PC_SERVER_PAGES_IN_FLIGHT, chapterPages.pages.size) - 1
                                    for (i in index..last) {
                                        val (name, openPage) = chapterPages.pages[i]
                                        if (i in pcInFlight || (i != index && name in analyzedKeys)) continue
                                        val file = File(pageScratchDir, "tmp-$i.img")
                                        openPage().use { input -> file.outputStream().use { out -> input.copyTo(out) } }
                                        val uri = UniFile.fromFile(file)!!.uri
                                        pcInFlight[i] = async(Dispatchers.IO) {
                                            engine.recognize(OcrImage(uri) { file.inputStream() })
                                        }
                                    }
                                    return pcInFlight.remove(index)!!.await()
                                }
                                chapterPages.pages.forEachIndexed { index, (fileName, streamFn) ->
                                    coroutineContext.ensureActive()
                                    if (fileName in analyzedKeys) {
                                        notifier.onPageProgress(
                                            translation.manga,
                                            translation.chapter.name,
                                            index + 1,
                                            totalPageCount,
                                            chapterNumber,
                                            currentSessionTotal(),
                                        )
                                        return@forEachIndexed
                                    }
                                    val cooldown = TranslationConcurrencyController.thermalCooldownMs(
                                        TranslationConcurrencyController.captureSnapshot(context).thermalStatus,
                                    )
                                    if (cooldown > 0L) delay(cooldown)
                                    val tmpPageFile = File(pageScratchDir, "tmp-$index.img")
                                    val tmpUni = UniFile.fromFile(tmpPageFile)!!
                                    var handedOffToAnalysis = false
                                    try {
                                        val ocrPair = if (pcServerEngine != null) {
                                            val firstPass = pcServerOcr(pcServerEngine, index)
                                            val refineId = firstPass.refineId
                                            val pageOcr = if (refineId != null) {
                                                runCatching { pcServerEngine.refine(refineId, firstPass.textCorrections) }
                                                    .getOrNull() ?: firstPass
                                            } else {
                                                firstPass
                                            }
                                            pageOcr to null
                                        } else {
                                            val splitPrefix = fileName.takeIf { it.contains("__") }?.substringBeforeLast("__")
                                            val prevSplitStream = if (splitPrefix != null) {
                                                chapterPages.pages.getOrNull(index - 1)
                                                    ?.takeIf { (pName, _) -> pName.substringBeforeLast("__") == splitPrefix }
                                                    ?.second
                                            } else {
                                                null
                                            }
                                            val nextSplitStream = if (splitPrefix != null) {
                                                chapterPages.pages.getOrNull(index + 1)
                                                    ?.takeIf { (nName, _) -> nName.substringBeforeLast("__") == splitPrefix }
                                                    ?.second
                                            } else {
                                                null
                                            }
                                            val stitch = if (prevSplitStream != null || nextSplitStream != null) {
                                                LivePageStitcher.writeFromStreams(
                                                    mainStream = streamFn,
                                                    previousStream = prevSplitStream,
                                                    nextStream = nextSplitStream,
                                                    out = tmpPageFile,
                                                )
                                            } else {
                                                streamFn().use { tmpPageFile.outputStream().use { out -> it.copyTo(out) } }
                                                null
                                            }
                                            val pageOcr = ocrEngineManager.withEngine(
                                                effectiveOcrType,
                                                translation.fromLang,
                                            ) { recognizer ->
                                                recognizer.recognize(OcrImage(tmpUni.uri) { tmpPageFile.inputStream() })
                                            }
                                            pageOcr to stitch
                                        }
                                        val (result, pageStitch) = ocrPair
                                        processedPages++
                                        translation.updateProgress(
                                            stage = TranslationStage.RECOGNIZING_TEXT,
                                            completedPages = processedPages.coerceAtMost(totalPageCount),
                                            totalPages = totalPageCount,
                                        )
                                        queueStore.markPageCompleted(
                                            chapterId = translation.chapter.id,
                                            pageIndex = (processedPages - 1).coerceAtLeast(0),
                                            totalPages = totalPageCount.coerceAtLeast(processedPages),
                                        )
                                        queueStore.updateProgress(
                                            chapterId = translation.chapter.id,
                                            state = PersistedTranslationState.EXTRACTING_OCR,
                                            completedStagePages = processedPages.coerceAtMost(totalPageCount),
                                            totalPages = totalPageCount,
                                            progressPercent = translation.progress.progressPercent,
                                            forceFlush = false,
                                        )
                                        accumulatedOcrTimeMs += result.metrics?.ocrTimeMs ?: 0L
                                        val blocks = result.blocks.map { block ->
                                            block.copy(text = normalizeTranslationText(block.text))
                                        }.filter {
                                            it.text.isNotBlank() &&
                                                (it.text.any(Char::isLetterOrDigit) || it.text.any { ch -> ch in "?!…" }) &&
                                                !TranslationRecoveryPolicy.isWatermarkOrCredit(it.text)
                                        }
                                        val includeSfx = translationPreferences.translateSoundEffects().get()
                                        val deferred = async(Dispatchers.Default) {
                                            try {
                                                permitPool.withPermit {
                                                    val pageBarriers = HashSet<Pair<String, String>>()
                                                    val pageTranslation = TranslationConcurrencyController.withBackgroundPriority {
                                                        analyzeAndConvertPage(
                                                            tmpFile = tmpUni,
                                                            blocks = blocks,
                                                            width = result.width,
                                                            height = result.height,
                                                            includeSoundEffects = includeSfx,
                                                            strictOcrGrouping = strictOcrGrouping,
                                                            balloons = result.balloons,
                                                            recordedBarriers = pageBarriers,
                                                            fromLang = translation.fromLang,
                                                        ).also {
                                                            applyServerLineStyles(it.blocks, blocks)
                                                            it.serverPatches = result.patches
                                                            if (pageStitch != null) {
                                                                val pTop = pageStitch.top.toFloat()
                                                                val pBot = (pageStitch.top + pageStitch.height).toFloat()
                                                                val (ownBlocks, foreignBlocks) = it.blocks.partition { blk ->
                                                                    (blk.y + blk.height * 0.5f).let { cy -> cy >= pTop && cy < pBot }
                                                                }
                                                                val kept = ownBlocks.toMutableList()
                                                                val reachFn = { blk: TranslationBlock -> maxOf(12f, 0.1f * blk.height) }
                                                                foreignBlocks.filter { blk ->
                                                                    minOf(blk.y + blk.height, pBot) - maxOf(blk.y, pTop) >= reachFn(blk)
                                                                }.forEach { blk ->
                                                                    blk.eraseOnly = true
                                                                    kept += blk
                                                                }
                                                                it.blocks = kept
                                                                cropToOwnPage(it, pageStitch.top, pageStitch.height)
                                                            }
                                                            if (result.balloons.isNotEmpty()) serverBalloonsByPage[fileName] = result.balloons
                                                            if (pageBarriers.isNotEmpty()) panelBarriersByPage[fileName] = pageBarriers
                                                        }
                                                    }.takeIf { it.blocks.isNotEmpty() }
                                                    val analyzedNow = synchronized(pagesLock) {
                                                        if (pageTranslation != null) pages[fileName] = pageTranslation
                                                        analyzedKeys.add(fileName)
                                                        newlyAnalyzedCount.incrementAndGet()
                                                    }
                                                    if (analyzedNow % 3 == 0) {
                                                        val snapshotPages = synchronized(pagesLock) { pages.toMap() }
                                                        val snapshotKeys = synchronized(pagesLock) { analyzedKeys.toSet() }
                                                        OcrChapterCheckpointStore.saveCheckpoint(
                                                            context = context,
                                                            chapterId = translation.chapter.id,
                                                            ocrEngineName = ocrCheckpointEngineName,
                                                            fromLangName = translation.fromLang.name,
                                                            pageCount = totalPageCount,
                                                            pages = snapshotPages,
                                                            ocrCompleted = false,
                                                            translationCompleted = false,
                                                            analyzedPageKeys = snapshotKeys,
                                                        )
                                                    }
                                                    fileName to pageTranslation
                                                }
                                            } finally {
                                                tmpPageFile.delete()
                                            }
                                        }
                                        handedOffToAnalysis = true
                                        analysisJobs.add(deferred)
                                    } finally {
                                        if (!handedOffToAnalysis) {
                                            tmpPageFile.delete()
                                        }
                                    }
                                    notifier.onPageProgress(
                                        translation.manga,
                                        translation.chapter.name,
                                        index + 1,
                                        totalPageCount,
                                        chapterNumber,
                                        currentSessionTotal(),
                                    )
                                }
                                analysisJobs.awaitAll()
                            }
                        }
                        synchronized(pagesLock) {
                            analyzedResults.forEach { (fileName, pageTranslation) ->
                                if (pageTranslation != null) pages[fileName] = pageTranslation
                                analyzedKeys.add(fileName)
                            }
                        }
                        ocrFinishedCleanly = true
                    } finally {
                        if (!ocrFinishedCleanly && analyzedKeys.isNotEmpty()) {
                            val snapshotPages = synchronized(pagesLock) { pages.toMap() }
                            val snapshotKeys = synchronized(pagesLock) { analyzedKeys.toSet() }
                            OcrChapterCheckpointStore.saveCheckpoint(
                                context = context,
                                chapterId = translation.chapter.id,
                                ocrEngineName = ocrCheckpointEngineName,
                                fromLangName = translation.fromLang.name,
                                pageCount = totalPageCount,
                                pages = snapshotPages,
                                ocrCompleted = false,
                                translationCompleted = false,
                                analyzedPageKeys = snapshotKeys,
                            )
                        }
                        pageScratchDir.deleteRecursively()
                    }
                    runCatching { pcServerEngine?.release() }
                    ocrEngineManager.releaseRescueCaches()
                    val memInfoNow = android.app.ActivityManager.MemoryInfo().also { info ->
                        (context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.getMemoryInfo(info)
                    }
                    if (memInfoNow.lowMemory || memInfoNow.availMem < WARM_OCR_MIN_AVAIL_BYTES) {
                        ocrEngineManager.release()
                    }
                    OcrChapterCheckpointStore.saveCheckpoint(
                        context = context,
                        chapterId = translation.chapter.id,
                        ocrEngineName = ocrCheckpointEngineName,
                        fromLangName = translation.fromLang.name,
                        pageCount = totalPageCount,
                        pages = pages,
                        ocrCompleted = true,
                        translationCompleted = false,
                        analyzedPageKeys = analyzedKeys.toSet(),
                    )
                }

                val automaticPages = pages.filterKeys { it !in reusedLivePageKeys }
                    .mapValuesTo(mutableMapOf()) { (_, page) ->
                        PageTranslation(
                            page.blocks.filter(::isTranslatableBlock).toMutableList(),
                            page.imgWidth,
                            page.imgHeight,
                        )
                    }
                withContext(Dispatchers.IO) {
                    val alreadyTranslated = cachedCheckpoint?.ocrCompleted == true &&
                        cachedCheckpoint.translationCompleted
                    if (!alreadyTranslated) {
                        translation.updateProgress(
                            stage = TranslationStage.TRANSLATING,
                            completedPages = 0,
                            totalPages = totalPageCount,
                        )
                        queueStore.updateProgress(
                            chapterId = translation.chapter.id,
                            state = PersistedTranslationState.TRANSLATING,
                            completedStagePages = 0,
                            totalPages = totalPageCount,
                            progressPercent = translation.progress.progressPercent,
                            resumeAtMs = null,
                        )
                        notifier.onTextTranslation(
                            translation.manga,
                            translation.chapter.name,
                            totalPageCount,
                            chapterNumber,
                            currentSessionTotal(),
                        )

                        glossarySeedJob?.let { job -> withTimeoutOrNull(GLOSSARY_SEED_MAX_WAIT_MS) { job.join() } }

                        // Pipeline Overlapping: Dispatch network translation asynchronously
                        val translationDeferred = async(Dispatchers.IO) {
                            val comicCtx = ComicTranslationContext(
                                mangaTitle = translation.manga.title,
                                chapterName = translation.chapter.name,
                                sourceLanguage = translation.fromLang.code,
                                targetLanguage = translation.toLang.code,
                                onProgress = { completedTranslatedPages, translatedTotalPages, completedBatches, totalBatches ->
                                    if (completedBatches % 2 == 0) {
                                        TranslationCache.flush()
                                    }
                                    val safeTotal = totalPageCount.coerceAtLeast(1)
                                    val mappedPages = if (translatedTotalPages > 0 && translatedTotalPages < totalPageCount) {
                                        // Pages without translatable text are already done once translation advances
                                        (totalPageCount - translatedTotalPages) + completedTranslatedPages
                                    } else {
                                        completedTranslatedPages
                                    }.coerceIn(0, safeTotal)
                                    translation.updateProgress(
                                        stage = TranslationStage.TRANSLATING,
                                        completedPages = mappedPages,
                                        totalPages = totalPageCount,
                                    )
                                    queueStore.updateProgress(
                                        chapterId = translation.chapter.id,
                                        state = PersistedTranslationState.TRANSLATING,
                                        completedStagePages = mappedPages,
                                        totalPages = totalPageCount,
                                        progressPercent = translation.progress.progressPercent,
                                        forceFlush = false,
                                    )
                                    notifier.onTextTranslationBatchProgress(
                                        manga = translation.manga,
                                        chapterName = translation.chapter.name,
                                        completedPages = completedTranslatedPages,
                                        totalPages = translatedTotalPages,
                                        completedBatches = completedBatches,
                                        totalBatches = totalBatches,
                                        chapterNumber = chapterNumber,
                                        chapterTotal = currentSessionTotal(),
                                    )
                                },
                            )
                            ConnectedBubbleSentenceLinker.translateWithLinkedContext(
                                pages = automaticPages,
                                fromLang = translation.fromLang,
                                toLang = translation.toLang,
                                context = comicCtx,
                            ) { map, ctx ->
                                translateWithNormalizedRpgRanks(map) { m -> translator.translate(m, ctx) }
                            }
                        }

                        // While waiting for network LLM response, pre-extract and index manual candidates concurrently
                        val manualCandidatesByPage = pages.mapValues { (_, page) ->
                            page.blocks.filterNot(::isTranslatableBlock)
                                .filterNot {
                                    TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) ||
                                        TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(it.text, it.balloonDetected)
                                }
                        }

                        // Await LLM translation network result
                        translationDeferred.await()

                        translation.updateProgress(
                            stage = TranslationStage.APPLYING_TRANSLATION,
                            completedPages = 0,
                            totalPages = totalPageCount,
                        )
                        queueStore.updateProgress(
                            chapterId = translation.chapter.id,
                            state = PersistedTranslationState.RENDERING,
                            completedStagePages = 0,
                            totalPages = totalPageCount,
                            progressPercent = translation.progress.progressPercent,
                        )

                        // Multi-core parallel post-translation grouping across pages
                        val groupingPool = TranslationConcurrencyController.AdaptivePermitPool {
                            resolveEffectiveParallelPages(
                                configuredParallel,
                                TranslationConcurrencyController.captureSnapshot(context),
                            )
                        }
                        val chapterTranslationContext = ComicTranslationContext(
                            mangaTitle = translation.manga.title,
                            chapterName = translation.chapter.name,
                            sourceLanguage = translation.fromLang.code,
                            targetLanguage = translation.toLang.code,
                        )
                        supervisorScope {
                            automaticPages.map { (pageKey, page) ->
                                async(Dispatchers.Default) {
                                    groupingPool.withPermit {
                                        TranslationConcurrencyController.withBackgroundPriority {
                                            val balloons = serverBalloonsByPage[pageKey]
                                            val barrierSet = panelBarriersByPage[pageKey]
                                            page.blocks = TranslationBlockGrouper.group(
                                                page.blocks,
                                                strict = strictOcrGrouping,
                                                readingOrderMode = readingOrderMode,
                                                panelBarrier = { a, b -> hasRecordedBarrier(a, b, barrierSet) },
                                                sameBalloon = balloons?.let { list ->
                                                    { a, b -> ServerBalloonGeometry.sameBalloon(a, b, list) }
                                                },
                                            )
                                        }
                                    }
                                }
                            }.awaitAll()
                        }

                        var appliedPagesCount = 0
                        for ((pageKey, page) in pages) {
                            if (pageKey in reusedLivePageKeys) {
                                TranslationLayoutCollisionResolver.resolveInPlace(page.blocks, page.imgWidth, page.imgHeight)
                                appliedPagesCount++
                                continue
                            }
                            val manualCandidates = manualCandidatesByPage[pageKey].orEmpty()
                                .filterNot { TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) }
                            val absorbed = retranslateAbsorbedAndCrossBalloon(
                                blocks = automaticPages[pageKey]?.blocks.orEmpty(),
                            ) { targets ->
                                val freshMap = mutableMapOf(
                                    pageKey to PageTranslation(targets.toMutableList(), page.imgWidth, page.imgHeight),
                                )
                                ConnectedBubbleSentenceLinker.translateWithLinkedContext(
                                    pages = freshMap,
                                    fromLang = translation.fromLang,
                                    toLang = translation.toLang,
                                    context = chapterTranslationContext,
                                ) { map, ctx ->
                                    translateWithNormalizedRpgRanks(map) { m -> translator.translate(m, ctx) }
                                }
                            }
                            val translatedBlocks = absorbed
                                .onEach { b ->
                                    if (b.translation.isNotBlank()) {
                                        b.translation = fixPantingAndEllipsisArtifacts(
                                            source = b.text,
                                            translated = collapseRepeatedBalloonTranslation(b.translation),
                                            toLang = translation.toLang,
                                        )
                                    }
                                }
                                .filterNot {
                                    it.translation.isBlank() ||
                                        it.translation.contains("RTMTH", ignoreCase = true) ||
                                        TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) ||
                                        TranslationRecoveryPolicy.isWatermarkOrCredit(it.translation)
                                }
                            val combined = deduplicateSameBalloonBlocks(translatedBlocks) + manualCandidates
                            val orderComparator = TranslationBlockGrouper.resolveOrderComparator(combined, readingOrderMode)
                            page.blocks = combined.sortedWith(orderComparator).toMutableList()
                            TranslationLayoutCollisionResolver.resolveInPlace(page.blocks, page.imgWidth, page.imgHeight)
                            appliedPagesCount++
                        }
                        translation.updateProgress(
                            stage = TranslationStage.APPLYING_TRANSLATION,
                            completedPages = appliedPagesCount.coerceAtMost(totalPageCount),
                            totalPages = totalPageCount,
                        )
                        TranslationCache.flush()
                        OcrChapterCheckpointStore.saveCheckpoint(
                            context = context,
                            chapterId = translation.chapter.id,
                            ocrEngineName = ocrCheckpointEngineName,
                            fromLangName = translation.fromLang.name,
                            pageCount = totalPageCount,
                            pages = pages,
                            ocrCompleted = true,
                            translationCompleted = true,
                            analyzedPageKeys = analyzedKeys.toSet(),
                        )
                    } else {
                        translation.updateProgress(
                            stage = TranslationStage.APPLYING_TRANSLATION,
                            completedPages = totalPageCount,
                            totalPages = totalPageCount,
                        )
                    }

                    pages.values.forEach { page ->
                        runCatching { ensureAllBalloonTextErased(page.blocks, emptyList()) }
                        runCatching { coverOriginalText(page.blocks) }
                        runCatching { markStylizedCaptions(page.blocks) }
                        runCatching { harmonizeDialogueCasing(page.blocks) }
                        runCatching { TranslationPageFontNormalizer.normalize(page.blocks) }
                        inpaintedBlocksTotal += runCatching { ServerPatchComposer.apply(page) }.getOrDefault(0)
                    }

                    if (translationPreferences.inpainterAot().get() && AotInpaintClient.isDeviceSupported()) {
                        val inpaintStart = System.nanoTime()
                        activeInpaintJobs.incrementAndGet()
                        inpaintedBlocksTotal += try {
                            applyAotInpaintingToPages(
                                translation = translation,
                                chapterPages = chapterPages,
                                pages = pages,
                                chapterNumber = chapterNumber,
                            )
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (error: Throwable) {
                            logcat(LogPriority.WARN, error) {
                                "AOT-GAN post-processing failed; keeping translated chapter without neural patches"
                            }
                            0
                        } finally {
                            if (activeInpaintJobs.decrementAndGet() <= 0) {
                                activeInpaintJobs.set(0)
                                val hasMoreQueued = queueState.value.any {
                                    it.chapter.id != translation.chapter.id &&
                                        (it.status == Translation.State.QUEUE || it.status == Translation.State.TRANSLATING)
                                }
                                if (!hasMoreQueued) {
                                    runCatching { aotInpaintClient.close() }
                                    runCatching { bubblePopDetector.close() }
                                    runCatching { yoloBubbleDetector.close() }
                                    runCatching { closeInteriorRescueMlKit() }
                                }
                            }
                        }
                        accumulatedInpaintTimeMs = elapsedMs(inpaintStart)
                    }

                    if (translationPreferences.hybridInpainting().get()) {
                        val cvStart = System.nanoTime()
                        val cvCount = runCatching {
                            applyHybridOpenCvInpaintingToPages(chapterPages, pages, configuredParallel)
                        }.getOrDefault(0)
                        inpaintedBlocksTotal += cvCount
                        accumulatedInpaintTimeMs += elapsedMs(cvStart)
                    }

                    if (translationPreferences.preRenderDownloadedTranslations().get() && pages.isNotEmpty()) {
                        materializeDownloadedChapterPages(
                            translation = translation,
                            selectedOcrType = effectiveOcrType,
                            translationMangaDir = translationMangaDir,
                            chapterPages = chapterPages,
                            pages = pages,
                        )
                    }
                }
            }
            translation.updateProgress(
                stage = TranslationStage.FINALIZING,
                completedPages = totalPageCount,
                totalPages = totalPageCount,
            )
            queueStore.updateProgress(
                chapterId = translation.chapter.id,
                state = PersistedTranslationState.FINALIZING,
                completedStagePages = totalPageCount,
                totalPages = totalPageCount,
                progressPercent = translation.progress.progressPercent,
            )
            TranslationCache.flush()
            fileMutex.withLock {
                saveTranslatedPages(translationMangaDir, saveFile, pages)
            }
            if (runCatching { translationPreferences.saveTranslationDirectlyInCbz().get() }.getOrDefault(false)) {
                runCatching {
                    Injekt.get<TranslatedCbzExporter>().bakeTranslationIntoDownloadedCbzAtomic(
                        translation.manga,
                        translation.chapter,
                    )
                }.onFailure { err ->
                    logcat(LogPriority.WARN, err) { "Atomic CBZ bake failed for ${translation.chapter.name}" }
                }
            }
            OcrChapterCheckpointStore.clear(context, translation.chapter.id)
            autoResumeAttemptsByChapter.remove(translation.chapter.id)
            translation.updateProgress(
                stage = TranslationStage.COMPLETED,
                completedPages = totalPageCount,
                totalPages = totalPageCount,
                progressPercent = 100,
            )
            translation.status = Translation.State.TRANSLATED
            queueStore.updateProgress(
                chapterId = translation.chapter.id,
                state = PersistedTranslationState.COMPLETED,
                completedStagePages = totalPageCount,
                totalPages = totalPageCount,
                progressPercent = 100,
                resumeAtMs = null,
                errorMessage = null,
            )
            onChapterCompleted?.invoke(translation.manga, translation.chapter, true)
            logcat(LogPriority.INFO) {
                "OCR chapter engine=$selectedOcrType pages=$processedPages ocrMs=$accumulatedOcrTimeMs " +
                    "inpaintBlocks=$inpaintedBlocksTotal inpaintMs=$accumulatedInpaintTimeMs " +
                    "totalMs=${elapsedMs(pipelineStart)} failures=0"
            }
        } catch (error: Throwable) {
            if (error is CancellationException) throw error
            handleTranslationFailure(translation, error, totalPageCount)
            logcat(LogPriority.ERROR, error) {
                "OCR chapter failure engine=$selectedOcrType pages=$processedPages ocrMs=$accumulatedOcrTimeMs " +
                    "totalMs=${elapsedMs(pipelineStart)} failures=1 error=${error::class.simpleName}"
            }
        }
    }

    private fun handleTranslationFailure(
        translation: Translation,
        error: Throwable,
        totalPageCount: Int,
    ) {
        val providerException = generateSequence(error) { it.cause }
            .filterIsInstance<TranslationProviderException>()
            .firstOrNull()
        val isRateLimit = providerException?.category == TranslationFailureCategory.RATE_LIMIT
        val isNetworkError = providerException?.category == TranslationFailureCategory.CONNECTION ||
            generateSequence(error) { it.cause }.any { it is IOException }

        val attempts = autoResumeAttemptsByChapter.getOrDefault(translation.chapter.id, 0)
        if ((isRateLimit || isNetworkError) && attempts < MAX_AUTO_RESUME_ATTEMPTS) {
            autoResumeAttemptsByChapter[translation.chapter.id] = attempts + 1
            TranslationCache.flush()

            if (isRateLimit) {
                val delayMs = ((providerException?.retryAfterSeconds ?: 20L).coerceIn(15L, 120L)) * 1000L
                val resumeAtMs = System.currentTimeMillis() + delayMs
                translation.updateProgress(
                    stage = TranslationStage.WAITING_TRANSLATOR,
                    completedPages = translation.progress.completedPages,
                    totalPages = maxOf(translation.progress.totalPages, totalPageCount),
                    resumeAtMs = resumeAtMs,
                    detailMessage = providerException?.message ?: error.message,
                )
                translation.status = Translation.State.QUEUE
                queueStore.updateProgress(
                    chapterId = translation.chapter.id,
                    state = PersistedTranslationState.WAITING_TRANSLATOR,
                    completedStagePages = translation.progress.completedPages,
                    totalPages = translation.progress.totalPages,
                    progressPercent = translation.progress.progressPercent,
                    resumeAtMs = resumeAtMs,
                    errorMessage = providerException?.message ?: error.message,
                )
                notifier.onWaitingTranslator(translation.manga, translation.chapter.name, resumeAtMs)
                scheduleAutoResume(translation.chapter.id, delayMs, requireNetwork = false)
            } else {
                val delayMs = 10_000L
                val resumeAtMs = System.currentTimeMillis() + delayMs
                translation.updateProgress(
                    stage = TranslationStage.WAITING_NETWORK,
                    completedPages = translation.progress.completedPages,
                    totalPages = maxOf(translation.progress.totalPages, totalPageCount),
                    resumeAtMs = resumeAtMs,
                    detailMessage = error.message,
                )
                translation.status = Translation.State.QUEUE
                queueStore.updateProgress(
                    chapterId = translation.chapter.id,
                    state = PersistedTranslationState.WAITING_NETWORK,
                    completedStagePages = translation.progress.completedPages,
                    totalPages = translation.progress.totalPages,
                    progressPercent = translation.progress.progressPercent,
                    resumeAtMs = resumeAtMs,
                    errorMessage = error.message,
                )
                notifier.onWaitingNetwork(translation.manga, translation.chapter.name)
                scheduleAutoResume(translation.chapter.id, delayMs, requireNetwork = true)
            }
            return
        }

        autoResumeAttemptsByChapter.remove(translation.chapter.id)
        translation.updateProgress(
            stage = TranslationStage.FAILED,
            completedPages = translation.progress.completedPages,
            totalPages = maxOf(translation.progress.totalPages, totalPageCount),
            resumeAtMs = null,
            detailMessage = error.message,
        )
        translation.status = Translation.State.ERROR
        queueStore.updateProgress(
            chapterId = translation.chapter.id,
            state = PersistedTranslationState.FAILED,
            completedStagePages = translation.progress.completedPages,
            totalPages = translation.progress.totalPages,
            progressPercent = translation.progress.progressPercent,
            resumeAtMs = null,
            errorMessage = error.message,
        )
        notifier.onError(translation.manga, translation.chapter.name, error)
        onChapterCompleted?.invoke(translation.manga, translation.chapter, false)
    }

    private fun scheduleAutoResume(
        chapterId: Long,
        delayMs: Long,
        requireNetwork: Boolean,
    ) {
        runCatching {
            TranslationJob.scheduleDelayedResume(context, delayMs, requireNetwork = requireNetwork)
        }
        scope.launch {
            delay(delayMs)
            val pending = queueState.value.find { it.chapter.id == chapterId } ?: return@launch
            val stage = pending.progress.stage
            if (pending.status == Translation.State.QUEUE &&
                (stage == TranslationStage.WAITING_TRANSLATOR || stage == TranslationStage.WAITING_NETWORK) &&
                !isPaused
            ) {
                pending.updateProgress(
                    stage = TranslationStage.QUEUED,
                    completedPages = pending.progress.completedPages,
                    totalPages = pending.progress.totalPages,
                    progressPercent = pending.progress.progressPercent,
                    resumeAtMs = null,
                    detailMessage = null,
                )
                queueWakeSignal.value++
                TranslationJob.start(context)
            }
        }
    }

    internal suspend fun releaseEnginesForBenchmark() {
        ocrEngineManager.releaseRescueCaches()
        ocrEngineManager.release()
        translatorMutex.withLock {
            withContext(Dispatchers.IO) { textTranslator?.close() }
            textTranslator = null
            textTranslatorConfiguration = null
        }
        runCatching { aotInpaintClient.close() }
        runCatching { bubblePopDetector.close() }
        runCatching { yoloBubbleDetector.close() }
        runCatching { closeInteriorRescueMlKit() }
    }

    /**
     * Runs the exact production chapter pipeline over staged local image files to record accurate
     * per-stage timings before and after optimizations without mutating library/database state.
     */
    internal suspend fun benchmarkChapterDirectory(
        scenario: String,
        chapterId: Long,
        mangaTitle: String,
        chapterName: String,
        imageFiles: List<File>,
        outputFile: File,
        ocrType: OcrEngineType,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        includeSoundEffects: Boolean = true,
        releaseAfterOcr: Boolean = true,
        closeInpaintAfterRun: Boolean = true,
        overrideParallelPages: Int? = null,
    ): ChapterStageTimings {
        val totalStart = System.nanoTime()
        val translator = ensureTextTranslator(fromLang, toLang)
        val translatorEngineName = TextTranslators.fromPref(translationPreferences.translationEngine()).name
        val strictOcrGrouping = ocrType == OcrEngineType.PADDLE_OCR ||
            ocrType == OcrEngineType.AUTO_SMART ||
            ocrType == OcrEngineType.MEGA_OCR ||
            ocrType == OcrEngineType.PC_SERVER
        val readingOrderMode = runCatching { translationPreferences.ocrReadingOrderMode().get() }.getOrDefault(0)
        val localSource = sourceManager.get(LocalSource.ID) ?: error("LocalSource unavailable")
        val mangaObj = Manga.create().copy(id = -kotlin.math.abs(chapterId), title = mangaTitle, source = localSource.id)
        val chapterObj = Chapter.create().copy(
            id = chapterId,
            mangaId = mangaObj.id,
            name = chapterName,
            url = "/nox-bench/$chapterId",
        )
        val translation = Translation(localSource, mangaObj, chapterObj, fromLang, toLang)

        var ocrInitMs = 0L
        var ocrRecognizeMs = 0L
        var bubbleAnalysisMs = 0L
        var queueAndCacheIoMs = 0L
        var textTranslationMs = 0L
        var groupingAndLayoutMs = 0L
        var inpaintAotMs = 0L
        var inpaintOpenCvMs = 0L
        var fileWriteMs = 0L
        var inpaintedBlocksTotal = 0
        var processedPages = 0

        val qUpsertStart = System.nanoTime()
        queueStore.upsert(
            PersistedTranslationJob(
                chapterId = chapterId,
                mangaId = mangaObj.id,
                mangaTitle = mangaTitle,
                chapterName = chapterName,
                scanlator = null,
                sourceId = localSource.id,
                fromLangName = fromLang.name,
                toLangName = toLang.name,
                origin = TranslationRequestOrigin.USER_ACTION.name,
                state = PersistedTranslationState.PENDING,
            ),
        )
        queueAndCacheIoMs += elapsedMs(qUpsertStart)

        val pages = mutableMapOf<String, PageTranslation>()
        val chapterPages = ChapterPages(imageFiles.map { file -> file.name to { file.inputStream() } })
        val configuredParallel = overrideParallelPages ?: runCatching {
            translationPreferences.autoTranslateMaxParallelPages().get()
        }.getOrDefault(TranslationConcurrencyController.AUTO_PARALLEL_VALUE)
        val scratchDir = File(context.cacheDir, "nox-speed-bench-$chapterId").apply {
            deleteRecursively()
            mkdirs()
        }
        val permitPool = TranslationConcurrencyController.AdaptivePermitPool {
            overrideParallelPages?.coerceIn(
                TranslationConcurrencyController.MIN_PARALLEL_PAGES,
                TranslationConcurrencyController.MAX_PARALLEL_PAGES,
            ) ?: resolveEffectiveParallelPages(
                configuredParallel,
                TranslationConcurrencyController.captureSnapshot(context),
            )
        }
        val analysisAccumMs = AtomicLong(0L)

        try {
            chapterPages.use {
                val analyzedResults = withContext(Dispatchers.IO) {
                    val qStateStart = System.nanoTime()
                    queueStore.updateState(chapterId, PersistedTranslationState.EXTRACTING_OCR)
                    queueAndCacheIoMs += elapsedMs(qStateStart)

                    val analysisJobs = ArrayList<kotlinx.coroutines.Deferred<Pair<String, PageTranslation?>>>(imageFiles.size)
                    supervisorScope {
                        chapterPages.pages.forEachIndexed { index, (fileName, streamFn) ->
                            coroutineContext.ensureActive()
                            val tmpJavaFile = File(scratchDir, "tmp-$index.img")
                            val tmpUniFile = UniFile.fromFile(tmpJavaFile)!!
                            var handedOffToAnalysis = false
                            try {
                                streamFn().use { input ->
                                    tmpJavaFile.outputStream().use { out -> input.copyTo(out) }
                                }
                                val ocrStart = System.nanoTime()
                                val result = ocrEngineManager.withEngine(ocrType, fromLang) { recognizer ->
                                    recognizer.recognize(OcrImage(tmpUniFile.uri) { tmpJavaFile.inputStream() })
                                }
                                val ocrWallMs = elapsedMs(ocrStart)
                                val initMs = (result.metrics?.initializationTimeMs ?: 0L).coerceIn(0L, ocrWallMs)
                                ocrInitMs += initMs
                                ocrRecognizeMs += (ocrWallMs - initMs).coerceAtLeast(0L)
                                processedPages++

                                val qPageStart = System.nanoTime()
                                queueStore.markPageCompleted(
                                    chapterId = chapterId,
                                    pageIndex = processedPages - 1,
                                    totalPages = imageFiles.size.coerceAtLeast(processedPages),
                                )
                                queueAndCacheIoMs += elapsedMs(qPageStart)

                                val blocks = result.blocks.map { block ->
                                    block.copy(text = normalizeTranslationText(block.text))
                                }.filter { it.text.length > 1 && !TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) }

                                val deferred = async(Dispatchers.Default) {
                                    try {
                                        permitPool.withPermit {
                                            val analysisStart = System.nanoTime()
                                            val pageTranslation = TranslationConcurrencyController.withBackgroundPriority {
                                                analyzeAndConvertPage(
                                                    tmpFile = tmpUniFile,
                                                    blocks = blocks,
                                                    width = result.width,
                                                    height = result.height,
                                                    includeSoundEffects = includeSoundEffects,
                                                    strictOcrGrouping = strictOcrGrouping,
                                                )
                                            }
                                            analysisAccumMs.addAndGet(elapsedMs(analysisStart))
                                            fileName to pageTranslation.takeIf { it.blocks.isNotEmpty() }
                                        }
                                    } finally {
                                        tmpJavaFile.delete()
                                    }
                                }
                                handedOffToAnalysis = true
                                analysisJobs.add(deferred)
                            } finally {
                                if (!handedOffToAnalysis) {
                                    tmpJavaFile.delete()
                                }
                            }
                        }
                        analysisJobs.awaitAll()
                    }
                }
                analyzedResults.forEach { (fileName, pageTranslation) ->
                    if (pageTranslation != null) pages[fileName] = pageTranslation
                }
            }
            bubbleAnalysisMs = analysisAccumMs.get()

            if (releaseAfterOcr) {
                ocrEngineManager.releaseRescueCaches()
                val memInfoNow = android.app.ActivityManager.MemoryInfo().also { info ->
                    (context.getSystemService(Context.ACTIVITY_SERVICE) as? android.app.ActivityManager)?.getMemoryInfo(info)
                }
                if (memInfoNow.lowMemory || memInfoNow.availMem < WARM_OCR_MIN_AVAIL_BYTES) {
                    ocrEngineManager.release()
                }
            }

            val automaticPages = pages.mapValuesTo(mutableMapOf()) { (_, page) ->
                PageTranslation(
                    page.blocks.filter(::isTranslatableBlock).toMutableList(),
                    page.imgWidth,
                    page.imgHeight,
                )
            }

            withContext(Dispatchers.IO) {
                val transStart = System.nanoTime()
                val translationDeferred = async(Dispatchers.IO) {
                    translator.translate(
                        automaticPages,
                        ComicTranslationContext(
                            mangaTitle = mangaTitle,
                            chapterName = chapterName,
                        ),
                    )
                }
                val manualCandidatesByPage = pages.mapValues { (_, page) ->
                    page.blocks.filterNot(::isTranslatableBlock)
                        .filterNot {
                            TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) ||
                                TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(it.text, it.balloonDetected)
                        }
                }
                translationDeferred.await()
                textTranslationMs = elapsedMs(transStart)

                val groupStart = System.nanoTime()
                supervisorScope {
                    automaticPages.values.map { page ->
                        async(Dispatchers.Default) {
                            permitPool.withPermit {
                                TranslationConcurrencyController.withBackgroundPriority {
                                    page.blocks = TranslationBlockGrouper.group(
                                        page.blocks,
                                        strict = strictOcrGrouping,
                                        readingOrderMode = readingOrderMode,
                                    )
                                }
                            }
                        }
                    }.awaitAll()
                }
                pages.forEach { (pageKey, page) ->
                    val manualCandidates = manualCandidatesByPage[pageKey].orEmpty()
                        .filterNot { TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) }
                    val translatedBlocks = absorbSkippedFragments(automaticPages[pageKey]?.blocks.orEmpty())
                        .filterNot {
                            it.translation.isBlank() ||
                                it.translation.contains("RTMTH", ignoreCase = true) ||
                                TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) ||
                                TranslationRecoveryPolicy.isWatermarkOrCredit(it.translation)
                        }
                    val combined = translatedBlocks + manualCandidates
                    val orderComparator = TranslationBlockGrouper.resolveOrderComparator(combined, readingOrderMode)
                    page.blocks = combined.sortedWith(orderComparator).toMutableList()
                    TranslationLayoutCollisionResolver.resolveInPlace(page.blocks, page.imgWidth, page.imgHeight)
                }
                groupingAndLayoutMs = elapsedMs(groupStart)

                if (translationPreferences.inpainterAot().get() && AotInpaintClient.isDeviceSupported()) {
                    val aotStart = System.nanoTime()
                    queueStore.updateState(chapterId, PersistedTranslationState.RENDERING)
                    activeInpaintJobs.incrementAndGet()
                    inpaintedBlocksTotal += try {
                        applyAotInpaintingToPages(
                            translation = translation,
                            chapterPages = chapterPages,
                            pages = pages,
                            chapterNumber = 1,
                        )
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (_: Throwable) {
                        0
                    } finally {
                        if (activeInpaintJobs.decrementAndGet() <= 0) {
                            activeInpaintJobs.set(0)
                            if (closeInpaintAfterRun) {
                                runCatching { aotInpaintClient.close() }
                            }
                        }
                    }
                    inpaintAotMs = elapsedMs(aotStart)
                }

                if (translationPreferences.hybridInpainting().get()) {
                    val cvStart = System.nanoTime()
                    inpaintedBlocksTotal += runCatching {
                        applyHybridOpenCvInpaintingToPages(chapterPages, pages, overrideParallelPages ?: configuredParallel)
                    }.getOrDefault(0)
                    inpaintOpenCvMs = elapsedMs(cvStart)
                }
            }

            val writeStart = System.nanoTime()
            TranslationCache.flush()
            outputFile.parentFile?.mkdirs()
            fileMutex.withLock {
                outputFile.outputStream().buffered().use { buffered ->
                    Json.encodeToStream(pages, buffered)
                    buffered.flush()
                }
            }
            fileWriteMs = elapsedMs(writeStart)
        } finally {
            scratchDir.deleteRecursively()
            val qCleanStart = System.nanoTime()
            queueStore.remove(chapterId)
            queueAndCacheIoMs += elapsedMs(qCleanStart)
        }

        val totalBlocksCount = pages.values.sumOf { it.blocks.size }
        val translatableBlocksCount = pages.values.sumOf { p -> p.blocks.count(::isTranslatableBlock) }
        return ChapterStageTimings(
            scenario = scenario,
            ocrEngine = ocrType.name,
            translatorEngine = translatorEngineName,
            pagesCount = imageFiles.size,
            translatedPagesCount = pages.size,
            totalBlocksCount = totalBlocksCount,
            translatableBlocksCount = translatableBlocksCount,
            inpaintedBlocksCount = inpaintedBlocksTotal,
            outputBytes = if (outputFile.exists()) outputFile.length() else 0L,
            ocrInitMs = ocrInitMs,
            ocrRecognizeMs = ocrRecognizeMs,
            bubbleAnalysisMs = bubbleAnalysisMs,
            queueAndCacheIoMs = queueAndCacheIoMs,
            textTranslationMs = textTranslationMs,
            groupingAndLayoutMs = groupingAndLayoutMs,
            inpaintAotMs = inpaintAotMs,
            inpaintOpenCvMs = inpaintOpenCvMs,
            fileWriteMs = fileWriteMs,
            totalChapterMs = elapsedMs(totalStart),
        )
    }

    private fun saveTranslatedPages(
        translationMangaDir: UniFile,
        saveFile: String,
        pages: Map<String, PageTranslation>,
    ) {
        val existing = translationMangaDir.findFile(saveFile)
        val targetFile = existing
            ?: translationMangaDir.createFile(saveFile)
            ?: error("Não foi possível criar o arquivo de tradução.")

        val streamOpened = runCatching {
            val output = context.contentResolver.openOutputStream(targetFile.uri, "wt")
                ?: targetFile.openOutputStream()
            output.buffered().use { buffered ->
                Json.encodeToStream(pages, buffered)
                buffered.flush()
            }
        }
        if (streamOpened.isSuccess) return

        existing?.delete()
        val recreated = translationMangaDir.createFile(saveFile)
            ?: throw (
                streamOpened.exceptionOrNull()
                    ?: IllegalStateException("Não foi possível salvar o arquivo de tradução.")
                )
        recreated.openOutputStream().buffered().use { buffered ->
            Json.encodeToStream(pages, buffered)
            buffered.flush()
        }
    }

    private suspend fun applyAotInpaintingToPages(
        translation: Translation,
        chapterPages: ChapterPages,
        pages: Map<String, PageTranslation>,
        chapterNumber: Int,
    ): Int {
        val targetEntries = chapterPages.pages.filter { (fileName, _) ->
            pages[fileName]?.blocks?.any(AotPageInpainter::needsAotInpaint) == true
        }
        if (targetEntries.isEmpty()) return 0

        val strictOffline = runCatching {
            translationPreferences.translationStrictOfflineMode().get()
        }.getOrDefault(false)
        if (strictOffline && !aotInpaintClient.hasLocalModels()) {
            logcat(LogPriority.INFO) {
                "Strict offline mode active without local AOT-GAN models; falling back to local OpenCV cleanup"
            }
            return 0
        }

        try {
            coroutineContext.ensureActive()
            aotInpaintClient.ensureModelsAvailable(
                onDownloadRequired = {
                    DbnetNotification.post {
                        context.applicationContext.toast(
                            "AOT-GAN: baixando modelo de remoção de texto por IA (~11 MB)...",
                        )
                    }
                },
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Throwable) {
            logcat(LogPriority.WARN, error) { "AOT-GAN model unavailable; falling back to standard cleanup" }
            DbnetNotification.post {
                context.applicationContext.toast(
                    "AOT-GAN indisponível no momento; mantendo limpeza rápida de cor.",
                )
            }
            return 0
        }

        val scratchDir = File(context.cacheDir, "aot-inpaint").apply { mkdirs() }
        var inpaintedTotal = 0
        var consecutiveFailures = 0

        for ((idx, entry) in targetEntries.withIndex()) {
            coroutineContext.ensureActive()
            val (fileName, streamFn) = entry
            val pageTranslation = pages[fileName] ?: continue
            notifier.onInpaintingProgress(
                manga = translation.manga,
                chapterName = translation.chapter.name,
                page = idx + 1,
                totalPages = targetEntries.size,
                chapterNumber = chapterNumber,
                chapterTotal = currentSessionTotal(),
            )
            val tempImg = File.createTempFile("aot-page-", ".img", scratchDir)
            try {
                streamFn().use { input ->
                    tempImg.outputStream().use { out ->
                        input.copyTo(out)
                    }
                }
                when (val res = aotInpaintClient.inpaintPage(tempImg, pageTranslation)) {
                    is AotInpaintResult.Success -> {
                        inpaintedTotal += res.inpaintedBlocks
                        consecutiveFailures = 0
                    }
                    is AotInpaintResult.Failure -> {
                        consecutiveFailures++
                        logcat(LogPriority.WARN) { "AOT-GAN page failure ($fileName): ${res.reason}" }
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Throwable) {
                consecutiveFailures++
                logcat(LogPriority.WARN, error) { "AOT-GAN page error ($fileName)" }
            } finally {
                tempImg.delete()
            }
            if (consecutiveFailures >= 3) {
                logcat(LogPriority.WARN) { "Aborting remaining AOT-GAN pages after 3 consecutive failures" }
                break
            }
        }
        return inpaintedTotal
    }

    private suspend fun applyHybridOpenCvInpaintingToPages(
        chapterPages: ChapterPages,
        pages: Map<String, PageTranslation>,
        configuredParallel: Int = TranslationConcurrencyController.AUTO_PARALLEL_VALUE,
    ): Int {
        val eligiblePages = chapterPages.pages.filter { (fileName, _) ->
            pages[fileName]?.blocks?.any(eu.kanade.translation.detection.OpenCvPageInpainter::isEligibleForLocalInpaint) == true
        }
        if (eligiblePages.isEmpty()) return 0
        if (!com.paddle.ocr.util.OpenCVUtils.init(context)) return 0

        val inpainted = AtomicInteger(0)
        val permitPool = TranslationConcurrencyController.AdaptivePermitPool {
            resolveEffectiveParallelPages(
                configuredParallel,
                TranslationConcurrencyController.captureSnapshot(context),
            )
        }
        coroutineScope {
            eligiblePages.map { (fileName, streamFn) ->
                async(Dispatchers.Default) {
                    val pageTranslation = pages[fileName] ?: return@async
                    permitPool.withPermit {
                        val cooldown = TranslationConcurrencyController.thermalCooldownMs(
                            TranslationConcurrencyController.captureSnapshot(context).thermalStatus,
                        )
                        if (cooldown > 0L) delay(cooldown)
                        val bitmap = runCatching {
                            streamFn().use { BitmapFactory.decodeStream(it) }
                        }.getOrNull() ?: return@withPermit
                        try {
                            inpainted.addAndGet(
                                TranslationConcurrencyController.withBackgroundPriority {
                                    eu.kanade.translation.detection.OpenCvPageInpainter.inpaintPage(bitmap, pageTranslation)
                                },
                            )
                        } finally {
                            bitmap.recycle()
                        }
                    }
                }
            }.awaitAll()
        }
        return inpainted.get()
    }

    private suspend fun recognizeInteriorRescueCrop(
        fromLang: TextRecognizerLanguage,
        crop: Bitmap,
    ): List<OcrTextBlock> {
        val bos = java.io.ByteArrayOutputStream()
        crop.compress(Bitmap.CompressFormat.PNG, 100, bos)
        val bytes = bos.toByteArray()
        return interiorRescueMutex.withLock {
            val engine = if (interiorRescueMlKit != null && interiorRescueMlKitLang == fromLang) {
                interiorRescueMlKit!!
            } else {
                interiorRescueMlKit?.release()
                MlKitOcrEngine(context, fromLang).also {
                    interiorRescueMlKit = it
                    interiorRescueMlKitLang = fromLang
                }
            }
            engine.recognize(OcrImage(android.net.Uri.EMPTY) { bytes.inputStream() }).blocks
        }
    }

    private suspend fun closeInteriorRescueMlKit() {
        interiorRescueMutex.withLock {
            interiorRescueMlKit?.release()
            interiorRescueMlKit = null
            interiorRescueMlKitLang = null
        }
    }

    private suspend fun analyzeAndConvertPage(
        tmpFile: UniFile,
        blocks: List<OcrTextBlock>,
        width: Int,
        height: Int,
        includeSoundEffects: Boolean,
        strictOcrGrouping: Boolean,
        balloons: List<OcrBalloon> = emptyList(),
        recordedBarriers: MutableSet<Pair<String, String>>? = null,
        fromLang: TextRecognizerLanguage = TextRecognizerLanguage.ENGLISH,
        maxAnalysisPixels: Long = MAX_ANALYSIS_PIXELS,
        fastLive: Boolean = false,
    ): PageTranslation {
        fun wrapPanelBarrier(
            base: ((TranslationBlock, TranslationBlock) -> Boolean)?,
        ): ((TranslationBlock, TranslationBlock) -> Boolean)? =
            if (base == null && recordedBarriers == null) {
                null
            } else {
                { a, b ->
                    val blocked = base?.invoke(a, b) == true
                    if (blocked && recordedBarriers != null) {
                        for (ka in blockRectKeys(a)) {
                            for (kb in blockRectKeys(b)) {
                                recordedBarriers.add(orderedPairKey(ka, kb))
                            }
                        }
                    }
                    blocked
                }
            }

        if (blocks.isNotEmpty() && WebtoonBubbleAnalysisPlanner.shouldUseTiledAnalysis(width, height)) {
            val tiledTranslation = tryTiledPageAnalysis(
                tmpFile = tmpFile,
                blocks = blocks,
                width = width,
                height = height,
                includeSoundEffects = includeSoundEffects,
                strictOcrGrouping = strictOcrGrouping,
                balloons = balloons,
                recordedBarriers = recordedBarriers,
                fromLang = fromLang,
                fastLive = fastLive,
            )
            if (tiledTranslation != null) return tiledTranslation
        }

        val rawRegions = blocks.map { block -> TranslationRegion(block.x, block.y, block.width, block.height) }
        if (balloons.isNotEmpty()) {
            val bitmap = lazy { decodeAnalysisBitmap(tmpFile, width, height, maxAnalysisPixels) }
            val analyzer = lazy { bitmap.value?.let { createSpeechBubbleAnalyzer(it, width, height, rawRegions) } }
            val barrier = lazy {
                bitmap.value?.let {
                    eu.kanade.translation.recognizer.PanelBarrierDetector(
                        it,
                        width,
                        height,
                        rawRegions,
                        sharedPixels = analyzer.value?.sharedPixels,
                    )
                }
            }
            return try {
                convertToPageTranslation(
                    blocks = blocks,
                    width = width,
                    height = height,
                    includeSoundEffects = includeSoundEffects,
                    strictOcrGrouping = strictOcrGrouping,
                    analyzeBlocks = { targets -> analyzer.value?.let { analyzeTranslationBlocks(targets, it) } },
                    panelBarrier = wrapPanelBarrier { a, b -> barrier.value?.hasBarrierBetween(a, b) == true },
                    balloons = balloons,
                )
            } finally {
                if (bitmap.isInitialized()) bitmap.value?.recycle()
            }
        }
        val analysisBitmap = decodeAnalysisBitmap(tmpFile, width, height, maxAnalysisPixels)
        return try {
            val effectiveBlocks = if (analysisBitmap != null) {
                val pinchSplit = eu.kanade.translation.recognizer.BalloonPinchFragmentSplitter.splitBlocks(
                    blocks = blocks,
                    bitmap = analysisBitmap,
                    pageWidth = width,
                    pageHeight = height,
                )
                val hSplit = eu.kanade.translation.recognizer.ConnectedBubblePartitioner.splitHorizontallyBridgedOcrBlocks(
                    blocks = pinchSplit,
                    bitmap = analysisBitmap,
                    pageWidth = width,
                    pageHeight = height,
                )
                eu.kanade.translation.recognizer.ConnectedBubblePartitioner.splitVerticallyBridgedOcrBlocks(
                    blocks = hSplit,
                    bitmap = analysisBitmap,
                    pageWidth = width,
                    pageHeight = height,
                )
            } else {
                blocks.flatMap(::expandMlKitFragmentsForBalloonSegmentation)
            }
            val effectiveRawRegions = effectiveBlocks.map { block ->
                TranslationRegion(block.x, block.y, block.width, block.height)
            }
            // Cache BubblePopMask & YoloBubbleMap per page so BalloonInteriorInkRescuer refreshes
            // reuse them directly with ZERO duplicate ONNX detector inferences!
            // Release optional detector sessions immediately under elevated native heap pressure
            // so offline/pre-render chapters stay lean (< 450 MB) even across long webtoons.
            val heapNowMb = android.os.Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
            val allowExtraDetectors = !fastLive && heapNowMb < OFFLINE_EXTRA_DETECTOR_HEAP_CAP_MB
            val allowBubblePop = (allowExtraDetectors || (fastLive && heapNowMb < 210L)) &&
                effectiveRawRegions.isNotEmpty() &&
                OcrModelManager.isBubblePopInstalled(context)
            val cachedBubbleMask = analysisBitmap?.let { bmp ->
                if (allowBubblePop) {
                    bubblePopDetector.detect(bmp)
                } else {
                    null
                }
            }
            val cachedYoloMap = analysisBitmap?.let { bmp ->
                val needsYolo = allowExtraDetectors &&
                    effectiveRawRegions.size >= 4 &&
                    OcrModelManager.isYoloBubbleInstalled(context)
                if (needsYolo) yoloBubbleDetector.detect(bmp, width, height) else null
            }
            val analyzer = analysisBitmap?.let {
                createSpeechBubbleAnalyzer(
                    bitmap = it,
                    pageWidth = width,
                    pageHeight = height,
                    sourceRegions = effectiveRawRegions,
                    precomputedBubbleMask = cachedBubbleMask,
                    precomputedYoloMap = cachedYoloMap,
                )
            }
            val barrierDetector = analysisBitmap?.let {
                eu.kanade.translation.recognizer.PanelBarrierDetector(
                    it,
                    width,
                    height,
                    effectiveRawRegions,
                    sharedPixels = analyzer?.sharedPixels,
                )
            }
            convertToPageTranslation(
                blocks = effectiveBlocks,
                width = width,
                height = height,
                includeSoundEffects = includeSoundEffects,
                strictOcrGrouping = strictOcrGrouping,
                analyzeBlocks = analyzer?.let { a -> { targetBlocks -> analyzeTranslationBlocks(targetBlocks, a) } },
                panelBarrier = wrapPanelBarrier(barrierDetector?.let { d -> d::hasBarrierBetween }),
                balloons = balloons,
                beforeGrouping = if (analysisBitmap != null) {
                    { targetBlocks ->
                        val rescued = BalloonInteriorInkRescuer.rescueBlocks(
                            bitmap = analysisBitmap,
                            pageWidth = width,
                            pageHeight = height,
                            blocks = targetBlocks,
                        ) { crop ->
                            recognizeInteriorRescueCrop(fromLang, crop)
                        }
                        if (rescued > 0) {
                            val updatedRawRegions = targetBlocks.map { TranslationRegion(it.x, it.y, it.width, it.height) }
                            val refreshedAnalyzer = createSpeechBubbleAnalyzer(
                                bitmap = analysisBitmap,
                                pageWidth = width,
                                pageHeight = height,
                                sourceRegions = updatedRawRegions,
                                precomputedBubbleMask = cachedBubbleMask,
                                precomputedYoloMap = cachedYoloMap,
                            )
                            analyzeTranslationBlocks(targetBlocks, refreshedAnalyzer)
                        }
                    }
                } else {
                    null
                },
            )
        } finally {
            analysisBitmap?.recycle()
        }
    }

    private suspend fun tryTiledPageAnalysis(
        tmpFile: UniFile,
        blocks: List<OcrTextBlock>,
        width: Int,
        height: Int,
        includeSoundEffects: Boolean,
        strictOcrGrouping: Boolean,
        balloons: List<OcrBalloon> = emptyList(),
        recordedBarriers: MutableSet<Pair<String, String>>? = null,
        fromLang: TextRecognizerLanguage = TextRecognizerLanguage.JAPANESE,
        fastLive: Boolean = false,
    ): PageTranslation? {
        val blankRows = BlankRowSampler.measure({ tmpFile.openInputStream() }, width, height)
        val slices = WebtoonBubbleAnalysisPlanner.planSlices(width, height, blankRows = blankRows)
        if (slices.isEmpty()) return null
        val decoder = runCatching {
            tmpFile.openInputStream().use { input ->
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    BitmapRegionDecoder.newInstance(input)
                } else {
                    @Suppress("DEPRECATION")
                    BitmapRegionDecoder.newInstance(input, false)
                }
            }
        }.getOrNull() ?: return null

        val decodeOpts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.RGB_565 }
        val tiledBarrierPairs = HashSet<Pair<TranslationBlock, TranslationBlock>>()
        var barrierScanDone = false
        fun pairKey(a: TranslationBlock, b: TranslationBlock): Pair<TranslationBlock, TranslationBlock> =
            if (System.identityHashCode(a) <= System.identityHashCode(b)) a to b else b to a
        try {
            val effectiveBlocks = if (balloons.isEmpty()) {
                partitionTiledOcrBlocks(blocks, slices, decoder, decodeOpts, width)
            } else {
                blocks
            }
            val rawRegions = effectiveBlocks.map { block -> TranslationRegion(block.x, block.y, block.width, block.height) }
            return convertToPageTranslation(
                blocks = effectiveBlocks,
                width = width,
                height = height,
                includeSoundEffects = includeSoundEffects,
                strictOcrGrouping = strictOcrGrouping,
                analyzeBlocks = { targetBlocks ->
                    val blockRegions = targetBlocks.map { TranslationRegion(it.x, it.y, it.width, it.height) }
                    val assignments = WebtoonBubbleAnalysisPlanner.assignIndicesToSlices(slices, blockRegions)
                    val shouldScanBarriers = !barrierScanDone
                    for ((sliceIndex, indices) in assignments) {
                        val slice = slices[sliceIndex]
                        val sliceDecodeOpts = if (fastLive && width.toLong() * slice.height > 1_200_000L) {
                            BitmapFactory.Options().apply {
                                inPreferredConfig = Bitmap.Config.RGB_565
                                inSampleSize = 2
                            }
                        } else {
                            decodeOpts
                        }
                        val sliceBitmap = runCatching {
                            decoder.decodeRegion(Rect(0, slice.top, width, slice.bottom), sliceDecodeOpts)
                        }.getOrNull() ?: continue
                        try {
                            val localRawRegions = WebtoonBubbleAnalysisPlanner.toSliceLocalRegions(rawRegions, slice)
                            val analyzer = createSpeechBubbleAnalyzer(
                                bitmap = sliceBitmap,
                                pageWidth = width,
                                pageHeight = slice.height,
                                sourceRegions = localRawRegions,
                                instanceScope = "slice_${sliceIndex}_${slice.top}",
                            )
                            val localBlocksByIdx = HashMap<Int, TranslationBlock>(indices.size)
                            for (blockIdx in indices) {
                                val block = targetBlocks[blockIdx]
                                val localBlock = WebtoonBubbleAnalysisPlanner.toSliceLocalBlock(block, slice)
                                val analysis = WebtoonBubbleAnalysisPlanner.shiftAnalysisToPage(
                                    analysis = analyzer.analyze(localBlock),
                                    slice = slice,
                                    pageWidth = width,
                                    pageHeight = height,
                                )
                                applyBubbleAnalysis(block, analysis)
                                val localShifted = localBlock.copy(
                                    layoutRegion = analysis.layoutRegion.copy(y = analysis.layoutRegion.y - slice.top),
                                    cleanupRegion = analysis.cleanupRegion.copy(y = analysis.cleanupRegion.y - slice.top),
                                    backgroundColor = analysis.backgroundColor,
                                    foregroundColor = analysis.foregroundColor,
                                    balloonDetected = analysis.balloonDetected,
                                )
                                localBlocksByIdx[blockIdx] = localShifted
                            }
                            if (shouldScanBarriers) {
                                val sliceBarrier = eu.kanade.translation.recognizer.PanelBarrierDetector(
                                    sliceBitmap,
                                    width,
                                    slice.height,
                                    localRawRegions,
                                    sharedPixels = analyzer.sharedPixels,
                                )
                                for (posA in indices.indices) {
                                    val idxA = indices[posA]
                                    val locA = localBlocksByIdx[idxA] ?: continue
                                    for (posB in posA + 1 until indices.size) {
                                        val idxB = indices[posB]
                                        val locB = localBlocksByIdx[idxB] ?: continue
                                        val vGap = maxOf(locA.y - (locB.y + locB.height), locB.y - (locA.y + locA.height), 0f)
                                        val hGap = maxOf(locA.x - (locB.x + locB.width), locB.x - (locA.x + locA.width), 0f)
                                        val lineH = maxOf(locA.symHeight, locB.symHeight, 12f)
                                        val maxW = maxOf(locA.width, locB.width, 12f)
                                        if (vGap > lineH * 6.5f || hGap > maxW * 1.8f) continue
                                        if (sliceBarrier.hasBarrierBetween(locA, locB)) {
                                            tiledBarrierPairs += pairKey(targetBlocks[idxA], targetBlocks[idxB])
                                        }
                                    }
                                }
                            }
                        } finally {
                            sliceBitmap.recycle()
                        }
                    }
                    if (shouldScanBarriers) barrierScanDone = true
                },
                panelBarrier = { a, b ->
                    val crossSliceDisjoint = (a.balloonDetected && b.balloonDetected) &&
                        run {
                            val ra = a.layoutRegion
                            val rb = b.layoutRegion
                            if (ra != null && rb != null) {
                                val iw = (minOf(ra.x + ra.width, rb.x + rb.width) - maxOf(ra.x, rb.x)).coerceAtLeast(0f)
                                val ih = (minOf(ra.y + ra.height, rb.y + rb.height) - maxOf(ra.y, rb.y)).coerceAtLeast(0f)
                                val overlapTooSmall = (iw * ih) / minOf(ra.width * ra.height, rb.width * rb.height).coerceAtLeast(1f) < 0.12f
                                if (!overlapTooSmall) {
                                    false
                                } else {
                                    // Do not treat stacked lines of the same single speech oval split at a tile border
                                    // as separate bubbles when no actual outline barrier was detected between them.
                                    val srcOverlapX = (minOf(a.x + a.width, b.x + b.width) - maxOf(a.x, b.x)).coerceAtLeast(0f)
                                    val minSrcW = minOf(a.width, b.width).coerceAtLeast(1f)
                                    val vGapSrc = maxOf(a.y - (b.y + b.height), b.y - (a.y + a.height), 0f)
                                    val lineH = maxOf(a.symHeight, b.symHeight, 12f)
                                    val upper = if (a.y <= b.y) a else b
                                    val lastChar = upper.text.trimEnd().lastOrNull()
                                    val openSentence = lastChar != null && lastChar !in charArrayOf('.', '!', '?', '…', '。', '！', '？')
                                    val sameColumnContinuation = openSentence &&
                                        srcOverlapX >= minSrcW * 0.50f &&
                                        vGapSrc <= lineH * 1.10f
                                    !sameColumnContinuation
                                }
                            } else false
                        }
                    val blocked = pairKey(a, b) in tiledBarrierPairs || crossSliceDisjoint
                    if (blocked && recordedBarriers != null) {
                        for (ka in blockRectKeys(a)) {
                            for (kb in blockRectKeys(b)) {
                                recordedBarriers.add(orderedPairKey(ka, kb))
                            }
                        }
                    }
                    blocked
                },
                balloons = balloons,
                beforeGrouping = { targetBlocks ->
                    val blockRegions = targetBlocks.map { TranslationRegion(it.x, it.y, it.width, it.height) }
                    val assignments = WebtoonBubbleAnalysisPlanner.assignIndicesToSlices(slices, blockRegions)
                    var rescuedTotal = 0
                    for ((sliceIndex, indices) in assignments) {
                        val slice = slices[sliceIndex]
                        val sliceLocals = indices.map { idx ->
                            WebtoonBubbleAnalysisPlanner.toSliceLocalBlock(targetBlocks[idx], slice).copy(
                                layoutRegion = targetBlocks[idx].layoutRegion?.let { r -> r.copy(y = r.y - slice.top) },
                            )
                        }.toMutableList()
                        if (sliceLocals.none { it.backgroundColor != null && it.balloonDetected }) continue
                        val sliceBitmap = runCatching {
                            decoder.decodeRegion(Rect(0, slice.top, width, slice.bottom), decodeOpts)
                        }.getOrNull() ?: continue
                        try {
                            val beforeSize = sliceLocals.size
                            val rescued = BalloonInteriorInkRescuer.rescueBlocks(
                                bitmap = sliceBitmap,
                                pageWidth = width,
                                pageHeight = slice.height,
                                blocks = sliceLocals,
                            ) { crop ->
                                recognizeInteriorRescueCrop(fromLang, crop)
                            }
                            if (rescued > 0 && sliceLocals.size > beforeSize) {
                                val addedSliceLocals = sliceLocals.subList(beforeSize, sliceLocals.size)
                                val localRawRegions = sliceLocals.map { TranslationRegion(it.x, it.y, it.width, it.height) }
                                val refreshedAnalyzer = createSpeechBubbleAnalyzer(
                                    bitmap = sliceBitmap,
                                    pageWidth = width,
                                    pageHeight = slice.height,
                                    sourceRegions = localRawRegions,
                                    instanceScope = "slice_${sliceIndex}_${slice.top}",
                                )
                                for (newLocal in addedSliceLocals) {
                                    val analysis = WebtoonBubbleAnalysisPlanner.shiftAnalysisToPage(
                                        analysis = refreshedAnalyzer.analyze(newLocal),
                                        slice = slice,
                                        pageWidth = width,
                                        pageHeight = height,
                                    )
                                    val shifted = newLocal.copy(
                                        y = newLocal.y + slice.top,
                                        sourceRegions = newLocal.sourceRegions.map { r -> r.copy(y = r.y + slice.top) },
                                    )
                                    applyBubbleAnalysis(shifted, analysis)
                                    targetBlocks += shifted
                                    rescuedTotal++
                                }
                            }
                        } finally {
                            sliceBitmap.recycle()
                        }
                    }
                },
            )
        } finally {
            decoder.recycle()
        }
    }

    private fun partitionTiledOcrBlocks(
        blocks: List<OcrTextBlock>,
        slices: List<WebtoonBubbleAnalysisPlanner.SliceWindow>,
        decoder: BitmapRegionDecoder,
        decodeOpts: BitmapFactory.Options,
        pageWidth: Int,
    ): List<OcrTextBlock> {
        if (blocks.isEmpty()) return blocks
        val out = ArrayList<OcrTextBlock>(blocks.size + 4)
        val handledIndices = HashSet<Int>(blocks.size)
        for (slice in slices) {
            val matching = ArrayList<Pair<Int, OcrTextBlock>>()
            for ((idx, blk) in blocks.withIndex()) {
                if (idx in handledIndices) continue
                val top = blk.y
                val bottom = blk.y + blk.height
                if (top >= slice.top - 4f && bottom <= slice.bottom + 4f) {
                    matching += idx to blk
                }
            }
            if (matching.isEmpty()) continue
            val sliceBitmap = runCatching {
                decoder.decodeRegion(Rect(0, slice.top, pageWidth, slice.bottom), decodeOpts)
            }.getOrNull() ?: continue
            try {
                val localBlocks = matching.map { (_, b) ->
                    b.copy(
                        y = (b.y - slice.top).coerceIn(0f, (slice.height - 1).coerceAtLeast(1).toFloat()),
                        fragments = b.fragments.map { frag -> frag.copy(y = frag.y - slice.top) },
                    )
                }
                val pinchSplit = eu.kanade.translation.recognizer.BalloonPinchFragmentSplitter.splitBlocks(
                    blocks = localBlocks,
                    bitmap = sliceBitmap,
                    pageWidth = pageWidth,
                    pageHeight = slice.height,
                )
                val hSplit = eu.kanade.translation.recognizer.ConnectedBubblePartitioner.splitHorizontallyBridgedOcrBlocks(
                    blocks = pinchSplit,
                    bitmap = sliceBitmap,
                    pageWidth = pageWidth,
                    pageHeight = slice.height,
                )
                val vSplit = eu.kanade.translation.recognizer.ConnectedBubblePartitioner.splitVerticallyBridgedOcrBlocks(
                    blocks = hSplit,
                    bitmap = sliceBitmap,
                    pageWidth = pageWidth,
                    pageHeight = slice.height,
                )
                vSplit.forEach { splitBlk ->
                    out += splitBlk.copy(
                        y = splitBlk.y + slice.top,
                        fragments = splitBlk.fragments.map { frag -> frag.copy(y = frag.y + slice.top) },
                    )
                }
                matching.forEach { (idx, _) -> handledIndices += idx }
            } finally {
                sliceBitmap.recycle()
            }
        }
        blocks.forEachIndexed { idx, blk ->
            if (idx !in handledIndices) out += blk
        }
        return out
    }

    private suspend fun convertToPageTranslation(
        blocks: List<OcrTextBlock>,
        width: Int,
        height: Int,
        includeSoundEffects: Boolean,
        strictOcrGrouping: Boolean,
        analyzeBlocks: ((List<TranslationBlock>) -> Unit)?,
        panelBarrier: ((TranslationBlock, TranslationBlock) -> Boolean)? = null,
        balloons: List<OcrBalloon> = emptyList(),
        beforeGrouping: (suspend (MutableList<TranslationBlock>) -> Unit)? = null,
    ): PageTranslation {
        val analyze: ((List<TranslationBlock>) -> Unit)? = if (balloons.isEmpty() || analyzeBlocks == null) {
            analyzeBlocks
        } else {
            { targetBlocks ->
                val needPhone = targetBlocks.filter { block ->
                    val index = ServerBalloonGeometry.balloonOf(block, balloons)
                    index == null || balloons[index].backgroundColor == null
                }
                if (needPhone.isNotEmpty()) analyzeBlocks(needPhone)
                applyServerBalloons(targetBlocks, balloons, width, height)
            }
        }
        val sameBalloon: ((TranslationBlock, TranslationBlock) -> Boolean?)? = if (balloons.isEmpty()) {
            null
        } else {
            { a, b -> ServerBalloonGeometry.sameBalloon(a, b, balloons) }
        }
        val translation = PageTranslation(imgWidth = width.toFloat(), imgHeight = height.toFloat())
        for (block in blocks) {
            val normalizedBlockText = if (block.text.any { it in 'a'..'z' || it in 'A'..'Z' } &&
                block.text.none { it in '\u3040'..'\u9FFF' || it in '\uAC00'..'\uD7AF' }
            ) {
                eu.kanade.translation.recognizer.MlKitOcrEngine.normalizeRecognizedEnglishText(block.text)
            } else {
                block.text
            }
            translation.blocks.add(
                TranslationBlock(
                    text = normalizedBlockText, width = block.width, height = block.height,
                    symWidth = block.symbolWidth, symHeight = block.symbolHeight, angle = block.angle,
                    x = block.x, y = block.y,
                    dbnetCleanupMask = block.dbnetCleanupMask,
                    sourceTexts = listOf(normalizedBlockText.trim()),
                    serverBalloon = block.balloonIndex,
                    serverPanel = block.panel,
                    readingOrder = block.readingOrder,
                ).withReliableSourceMetrics(),
            )
        }
        if (analyze == null) {
            applyServerLineHints(translation.blocks, blocks)
            if (!includeSoundEffects) {
                translation.blocks.removeAll { block ->
                    isLikelySoundEffect(block, width, height) ||
                        block.fontStyle == SERVER_SFX ||
                        block.regionType == TranslationBlock.REGION_TYPE_SFX
                }
            }
            translation.blocks.removeAll { block -> TranslationRecoveryPolicy.isWatermarkOrCredit(block.text) }
            return translation
        }
        analyze(translation.blocks)
        beforeGrouping?.invoke(translation.blocks)
        val readingOrderMode = runCatching { translationPreferences.ocrReadingOrderMode().get() }.getOrDefault(0)
        translation.blocks = groupWithSelectiveReanalysis(
            blocks = translation.blocks,
            strict = strictOcrGrouping,
            readingOrderMode = readingOrderMode,
            panelBarrier = panelBarrier,
            analyzeBlocks = analyze,
            sameBalloon = sameBalloon,
        )
        translation.blocks.forEachIndexed { idx, blk ->
            if (blk.balloonDetected && blk.balloonCompartmentId == null) {
                blk.balloonCompartmentId = idx + 1
            }
        }
        val orderComparator = TranslationBlockGrouper.resolveOrderComparator(translation.blocks, readingOrderMode)
        ConnectedBubbleSentenceLinker.linkAdjacentSplitSentences(
            blocks = translation.blocks,
            orderComparator = orderComparator,
            panelBarrier = panelBarrier,
        )
        keepAsidesInPlace(translation.blocks, width.toFloat())
        applyServerLineHints(translation.blocks, blocks)
        if (!includeSoundEffects) {
            translation.blocks.removeAll { block ->
                isLikelySoundEffect(block, width, height) ||
                    block.fontStyle == SERVER_SFX ||
                    block.regionType == TranslationBlock.REGION_TYPE_SFX
            }
        }
        translation.blocks.removeAll { block ->
            TranslationRecoveryPolicy.isWatermarkOrCredit(block.text) ||
                isLikelyFragmentedArtworkNoise(block)
        }
        return translation
    }

    private fun markStylizedCaptions(blocks: List<TranslationBlock>) {
        if (translationPreferences.keepStylizedOriginal().get()) {
            for (block in blocks) {
                if (block.balloonDetected || block.translation.isBlank() || block.eraseOnly) continue
                if (block.regionType == TranslationBlock.REGION_TYPE_SFX) {
                    block.captionOnly = true
                    block.aotPatchBase64 = null
                    block.aotPatchRegion = null
                }
            }
        }
    }

    /**
     * Ported from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only).
     * OCR, layout, translation and cleanup of a single page for live reading without prior download.
     */
    suspend fun translateLivePage(
        imageFile: File,
        fromLang: TextRecognizerLanguage,
        toLang: TextTranslatorLanguage,
        mangaTitle: String,
        chapterName: String,
        pcServerEngine: PcServerOcrEngine?,
        ownTop: Int = 0,
        ownHeight: Int? = null,
        previousLines: List<Pair<String, String>> = emptyList(),
        ocrOverride: OcrPage? = null,
        reuse: Map<String, String> = emptyMap(),
        fastLive: Boolean = false,
    ): LivePageResult = withContext(Dispatchers.IO) {
        val totalStartMs = android.os.SystemClock.elapsedRealtime()
        val uni = UniFile.fromFile(imageFile) ?: return@withContext LivePageResult(null)
        val image = OcrImage(uni.uri) { imageFile.inputStream() }
        val ocrType = OcrEngineType.fromPref(translationPreferences.ocrEngine())
        val allowPcServer = pcServerEngine != null && !translationPreferences.translationStrictOfflineMode().get()
        val effectiveLocalOcr = if (ocrType == OcrEngineType.PC_SERVER && !allowPcServer) {
            OcrEngineType.MEGA_OCR
        } else {
            ocrType
        }
        val ocrStartMs = android.os.SystemClock.elapsedRealtime()
        val result = ocrOverride ?: if (allowPcServer) {
            pcServerEngine.recognize(image)
        } else {
            ocrEngineManager.withEngine(effectiveLocalOcr, fromLang) { engine ->
                if (fastLive) engine.recognizeFast(image) else engine.recognize(image)
            }
        }
        val ocrMs = android.os.SystemClock.elapsedRealtime() - ocrStartMs
        val ocrMetrics = result.metrics
        val resolvedEngineTag = ocrMetrics?.engineTag?.takeIf { it.isNotBlank() }
            ?: result.blocks.firstNotNullOfOrNull { it.sourceEngine }
            ?: effectiveLocalOcr.name.lowercase()
        val refine = result.refineId?.takeIf { ocrOverride == null && allowPcServer }
        val units = HashMap<String, String>()
        fun heapMb(): Float = (android.os.Debug.getNativeHeapAllocatedSize() / (1024f * 1024f))
        fun done(
            page: PageTranslation?,
            analyzeMs: Long = 0L,
            translateMs: Long = 0L,
            inpaintMs: Long = 0L,
            translatorTag: String = "",
        ): LivePageResult {
            val totalMs = android.os.SystemClock.elapsedRealtime() - totalStartMs
            val breakdown = eu.kanade.translation.live.LivePageTimingBreakdown(
                modelInitMs = ocrMetrics?.initializationTimeMs ?: 0L,
                detectMs = ocrMetrics?.detectionTimeMs ?: 0L,
                recognizeMs = ocrMetrics?.recognitionTimeMs ?: ocrMs,
                analyzeMs = analyzeMs,
                translateMs = translateMs,
                inpaintMs = inpaintMs,
                totalMs = totalMs,
                ocrEngineTag = resolvedEngineTag,
                translatorTag = translatorTag,
                nativeHeapMb = heapMb(),
            )
            return LivePageResult(page, refine, result.textCorrections, units, timing = breakdown)
        }

        val blocks = result.blocks.map { block ->
            block.copy(text = normalizeTranslationText(block.text))
        }.filter {
            it.text.isNotBlank() &&
                (it.text.any(Char::isLetterOrDigit) || it.text.any { ch -> ch in "?!…" }) &&
                !TranslationRecoveryPolicy.isWatermarkOrCredit(it.text)
        }
        if (blocks.isEmpty()) {
            logcat(LogPriority.INFO) {
                "LivePageTiming totalMs=${android.os.SystemClock.elapsedRealtime() - totalStartMs} ocrMs=$ocrMs analyzeMs=0 translateMs=0 maskMs=0 ocrEngine=$effectiveLocalOcr blocks=0"
            }
            return@withContext done(null)
        }

        val strict = effectiveLocalOcr == OcrEngineType.PADDLE_OCR ||
            effectiveLocalOcr == OcrEngineType.AUTO_SMART ||
            effectiveLocalOcr == OcrEngineType.MEGA_OCR ||
            effectiveLocalOcr == OcrEngineType.PC_SERVER
        val readingOrderMode = runCatching { translationPreferences.ocrReadingOrderMode().get() }.getOrDefault(0)
        val liveBarriers = HashSet<Pair<String, String>>()
        val analyzeStartMs = android.os.SystemClock.elapsedRealtime()
        val page = withContext(Dispatchers.Default) {
            analyzeAndConvertPage(
                tmpFile = uni,
                blocks = blocks,
                width = result.width,
                height = result.height,
                includeSoundEffects = translationPreferences.translateSoundEffects().get(),
                strictOcrGrouping = strict,
                balloons = result.balloons,
                recordedBarriers = liveBarriers,
                fromLang = fromLang,
                maxAnalysisPixels = if (fastLive) LIVE_MAX_ANALYSIS_PIXELS else MAX_ANALYSIS_PIXELS,
                fastLive = fastLive,
            ).also {
                applyServerLineStyles(it.blocks, blocks)
                applyServerLineHints(it.blocks, blocks)
                it.serverPatches = result.patches
            }
        }
        val analyzeMs = android.os.SystemClock.elapsedRealtime() - analyzeStartMs
        if (page.blocks.isEmpty()) {
            logcat(LogPriority.INFO) {
                "LivePageTiming totalMs=${android.os.SystemClock.elapsedRealtime() - totalStartMs} ocrMs=$ocrMs analyzeMs=$analyzeMs translateMs=0 maskMs=0 ocrEngine=$effectiveLocalOcr blocks=0"
            }
            return@withContext done(null)
        }

        val pageTop = ownTop.toFloat()
        val pageBottom = (ownTop + (ownHeight ?: result.height)).toFloat()
        val stitched = ownHeight != null && (ownTop > 0 || ownHeight < result.height)
        val eraseOnly = mutableListOf<TranslationBlock>()
        if (stitched) {
            val (own, foreign) = page.blocks.partition { (it.y + it.height / 2f).let { cy -> cy >= pageTop && cy < pageBottom } }
            page.blocks = own.toMutableList()
            val reach = { b: TranslationBlock -> maxOf(12f, 0.1f * b.height) }
            foreign.filter { minOf(it.y + it.height, pageBottom) - maxOf(it.y, pageTop) >= reach(it) }.forEach {
                it.eraseOnly = true
                it.translation = ""
                eraseOnly += it
            }
            if (page.blocks.isEmpty() && eraseOnly.isEmpty()) return@withContext done(null)
        }

        val automatic = PageTranslation(page.blocks.filter(::isTranslatableBlock).toMutableList(), page.imgWidth, page.imgHeight)
        val manualCandidates = page.blocks.filterNot(::isTranslatableBlock)
            .filterNot {
                TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) ||
                    TranslationRecoveryPolicy.isGibberishOrArcaneRuneNoise(it.text, it.balloonDetected)
            }
        val comicContext = ComicTranslationContext(
            mangaTitle = mangaTitle,
            chapterName = chapterName,
            previousLines = previousLines,
            sourceLanguage = fromLang.code,
            targetLanguage = toLang.code,
        )

        suspend fun translateUnits(targets: List<TranslationBlock>) {
            if (targets.isEmpty()) return
            val fresh = targets.filter { b ->
                val known = reuse[LiveRefinement.key(b.text)]
                if (known != null) b.translation = known
                known == null
            }
            if (fresh.isNotEmpty()) {
                val freshMap = mutableMapOf(LIVE_PAGE_KEY to PageTranslation(fresh.toMutableList(), page.imgWidth, page.imgHeight))
                val translator = ensureTextTranslator(fromLang, toLang, TranslationRequestOrigin.USER_ACTION)
                ConnectedBubbleSentenceLinker.translateWithLinkedContext(
                    pages = freshMap,
                    fromLang = fromLang,
                    toLang = toLang,
                    context = comicContext,
                ) { map, ctx ->
                    translateWithNormalizedRpgRanks(map) { m -> translator.translate(m, ctx) }
                }
            }
            targets.forEach { b -> if (b.translation.isNotBlank()) units[LiveRefinement.key(b.text)] = b.translation }
        }

        val translateStartMs = android.os.SystemClock.elapsedRealtime()
        if (automatic.blocks.isNotEmpty()) {
            ensureTextTranslator(fromLang, toLang, TranslationRequestOrigin.USER_ACTION)
            startGlossarySeeding(mangaTitle, fromLang, toLang)
            translateUnits(automatic.blocks)
            val balloons = result.balloons
            automatic.blocks = TranslationBlockGrouper.group(
                automatic.blocks,
                strict = strict,
                readingOrderMode = readingOrderMode,
                panelBarrier = { a, b -> hasRecordedBarrier(a, b, liveBarriers) },
                sameBalloon = if (balloons.isEmpty()) null else { a, b -> ServerBalloonGeometry.sameBalloon(a, b, balloons) },
            )
        }

        val absorbedBlocks = retranslateAbsorbedAndCrossBalloon(automatic.blocks, ::translateUnits)
        val translateMs = android.os.SystemClock.elapsedRealtime() - translateStartMs
        val maskStartMs = android.os.SystemClock.elapsedRealtime()

        val translatedBlocks = absorbedBlocks
            .onEach { b ->
                if (b.translation.isNotBlank()) {
                    b.translation = fixPantingAndEllipsisArtifacts(
                        source = b.text,
                        translated = collapseRepeatedBalloonTranslation(b.translation),
                        toLang = toLang,
                    )
                }
            }
            .filterNot {
                it.translation.isBlank() ||
                    it.translation.contains("RTMTH", ignoreCase = true) ||
                    TranslationRecoveryPolicy.isWatermarkOrCredit(it.text) ||
                    TranslationRecoveryPolicy.isWatermarkOrCredit(it.translation)
            }
        val untranslatedInBalloon = absorbedBlocks.filter {
            it.translation.isBlank() && it.balloonDetected && !TranslationRecoveryPolicy.isWatermarkOrCredit(it.text)
        }
        val combined = deduplicateSameBalloonBlocks(translatedBlocks) + manualCandidates
        page.blocks = combined.sortedWith(TranslationBlockGrouper.resolveOrderComparator(combined, readingOrderMode))
            .toMutableList()
        ensureAllBalloonTextErased(page.blocks, untranslatedInBalloon)
        TranslationLayoutCollisionResolver.resolveInPlace(page.blocks, page.imgWidth, page.imgHeight)
        runCatching { coverOriginalText(page.blocks) }
        markStylizedCaptions(page.blocks)
        runCatching { harmonizeDialogueCasing(page.blocks) }
        runCatching { TranslationPageFontNormalizer.normalize(page.blocks) }
        page.blocks.addAll(eraseOnly)
        runCatching { ServerPatchComposer.apply(page, ownTop, pageBottom.toInt()) }

        if (translationPreferences.hybridInpainting().get() &&
            page.blocks.any { !it.balloonDetected && eu.kanade.translation.detection.OpenCvPageInpainter.isEligibleForLocalInpaint(it) } &&
            com.paddle.ocr.util.OpenCVUtils.init(context)
        ) {
            val bitmap = runCatching {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                imageFile.inputStream().use { BitmapFactory.decodeStream(it, null, bounds) }
                var sample = 1
                val curHeapMb = android.os.Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
                val maxPx = when {
                    fastLive -> 12_000_000L
                    curHeapMb >= OFFLINE_TIGHT_HEAP_MB -> 8_000_000L
                    else -> 12_000_000L
                }
                while (bounds.outWidth > 0 && bounds.outHeight > 0 &&
                    (bounds.outWidth / sample).toLong() * (bounds.outHeight / sample).toLong() > maxPx &&
                    bounds.outWidth / (sample * 2) >= 480
                ) {
                    sample *= 2
                }
                val opts = BitmapFactory.Options().apply {
                    inSampleSize = sample
                    inPreferredConfig = Bitmap.Config.ARGB_8888
                }
                imageFile.inputStream().use { BitmapFactory.decodeStream(it, null, opts) }
            }.getOrNull()
            if (bitmap != null) {
                try {
                    runCatching { eu.kanade.translation.detection.OpenCvPageInpainter.inpaintPage(bitmap, page) }
                } finally {
                    bitmap.recycle()
                }
            }
        }
        // Release optional BubblePop/YOLO/AOT ONNX sessions proactively after page analysis
        // whenever native heap exceeds threshold (both Live and Offline) so consecutive pages never stack models.
        val trimThresholdMb = if (fastLive) 220L else OFFLINE_TRIM_HEAP_MB
        val postHeapMb = android.os.Debug.getNativeHeapAllocatedSize() / (1024L * 1024L)
        if (postHeapMb >= trimThresholdMb) {
            runCatching { bubblePopDetector.close() }
            runCatching { yoloBubbleDetector.close() }
            runCatching { aotInpaintClient.close() }
            if (!fastLive || postHeapMb >= 250L) {
                runCatching { eu.kanade.translation.presentation.PreparedOverlayCache.clear() }
            }
        }
        val maskMs = android.os.SystemClock.elapsedRealtime() - maskStartMs
        TranslationCache.flush()
        if (stitched) cropToOwnPage(page, ownTop, ownHeight ?: result.height)
        val totalMs = android.os.SystemClock.elapsedRealtime() - totalStartMs
        logcat(LogPriority.INFO) {
            "LivePageTiming totalMs=$totalMs ocrMs=$ocrMs analyzeMs=$analyzeMs translateMs=$translateMs maskMs=$maskMs ocrEngine=$resolvedEngineTag blocks=${page.blocks.size} balloons=${page.blocks.count { it.balloonDetected }}"
        }
        done(
            page = page,
            analyzeMs = analyzeMs,
            translateMs = translateMs,
            inpaintMs = maskMs,
            translatorTag = TextTranslators.fromPref(translationPreferences.translationEngine()).name,
        )
    }

    private fun cropToOwnPage(page: PageTranslation, top: Int, height: Int) {
        page.blocks = page.blocks.map { it.movedBy(-top.toFloat()) }.toMutableList()
        page.serverPatches = page.serverPatches.map { p -> p.copy(y = p.y - top) }
        page.imgHeight = height.toFloat()
    }

    private fun absorbSkippedFragments(
        blocks: List<TranslationBlock>,
        crossBalloon: MutableList<Pair<TranslationBlock, TranslationBlock>>? = null,
    ): List<TranslationBlock> {
        if (blocks.none { it.translation.isBlank() }) return blocks
        fun gap(a: TranslationBlock, b: TranslationBlock) =
            (maxOf(a.y, b.y) - minOf(a.y + a.height, b.y + b.height)).coerceAtLeast(0f)
        fun rect(b: TranslationBlock) = TranslationRegion(b.x, b.y, b.width, b.height)
        fun union(a: TranslationRegion, b: TranslationRegion): TranslationRegion {
            val l = minOf(a.x, b.x)
            val t = minOf(a.y, b.y)
            return TranslationRegion(l, t, maxOf(a.x + a.width, b.x + b.width) - l, maxOf(a.y + a.height, b.y + b.height) - t)
        }
        val out = blocks.toMutableList()
        val absorbed = HashSet<Int>()
        for ((fragIndex, frag) in blocks.withIndex()) {
            if (frag.translation.isNotBlank() || frag.eraseOnly || frag.text.count(Char::isLetterOrDigit) < 1) continue
            if (TranslationRecoveryPolicy.isWatermarkOrCredit(frag.text)) continue
            val hostIndex = out.indices
                .filter { i ->
                    val t = out[i]
                    i != fragIndex && i !in absorbed && t.translation.isNotBlank() && !t.eraseOnly && !t.captionOnly &&
                        t.balloonDetected == frag.balloonDetected
                }
                .filter { i ->
                    val t = out[i]
                    val overlapX = minOf(t.x + t.width, frag.x + frag.width) - maxOf(t.x, frag.x)
                    val line = maxOf(frag.symHeight, t.symHeight, 8f)
                    overlapX >= 0.4f * minOf(t.width, frag.width) && gap(t, frag) <= 1.6f * line
                }
                .minByOrNull { gap(out[it], frag) } ?: continue
            val host = out[hostIndex]
            val fb = frag.serverBalloon
            val hb = host.serverBalloon
            if (fb != null && hb != null && fb != hb) {
                crossBalloon?.add(frag to host)
                continue
            }
            val area = union(rect(host), rect(frag))
            val above = frag.y < host.y
            out[hostIndex] = host.copy(
                text = if (above) frag.text + " " + host.text else host.text + " " + frag.text,
                x = area.x,
                y = area.y,
                width = area.width,
                height = area.height,
                sourceRegions = host.sourceRegions.ifEmpty { listOf(rect(host)) } +
                    frag.sourceRegions.ifEmpty { listOf(rect(frag)) },
                sourceCleanupRegions = host.sourceCleanupRegions + frag.sourceCleanupRegions,
                cleanupRegion = union(host.cleanupRegion ?: rect(host), frag.cleanupRegion ?: rect(frag)),
                layoutRegion = if (host.balloonDetected) {
                    host.layoutRegion
                } else {
                    union(host.layoutRegion ?: rect(host), frag.layoutRegion ?: rect(frag))
                },
                contourLeftFractions = if (host.balloonDetected) host.contourLeftFractions else emptyList(),
                contourRightFractions = if (host.balloonDetected) host.contourRightFractions else emptyList(),
                dbnetCleanupMask = null,
                serverBalloon = host.serverBalloon ?: frag.serverBalloon,
                readingOrder = listOfNotNull(host.readingOrder, frag.readingOrder).minOrNull(),
            )
            absorbed += fragIndex
        }
        return out
    }

    private suspend fun retranslateAbsorbedAndCrossBalloon(
        blocks: List<TranslationBlock>,
        translateUnits: suspend (List<TranslationBlock>) -> Unit,
    ): List<TranslationBlock> {
        val crossBalloon = mutableListOf<Pair<TranslationBlock, TranslationBlock>>()
        val absorbedBlocks = absorbSkippedFragments(blocks, crossBalloon)
        val merged = absorbedBlocks.filter { b -> blocks.none { it === b } }
        if (merged.isNotEmpty()) {
            val before = merged.map { it.translation }
            merged.forEach { it.translation = "" }
            runCatching { translateUnits(merged) }
            merged.forEachIndexed { i, b -> if (b.translation.isBlank()) b.translation = before[i] }
        }
        if (crossBalloon.isNotEmpty()) {
            val pairs = crossBalloon.filter { (frag, host) ->
                absorbedBlocks.any { it === frag } && absorbedBlocks.any { it === host }
            }
            val targets = pairs.flatMap { listOf(it.first, it.second) }.distinct()
            val before = targets.map { it.translation }
            targets.forEach { it.translation = "" }
            runCatching { translateUnits(targets) }
            for ((i, b) in targets.withIndex()) {
                if (b.translation.isBlank()) runCatching { translateUnits(listOf(b)) }
                if (b.translation.isBlank()) b.translation = before[i]
            }
        }
        return absorbedBlocks
    }

    private fun rectKey(region: TranslationRegion): String =
        "${kotlin.math.round(region.x).toInt()},${kotlin.math.round(region.y).toInt()}," +
            "${kotlin.math.round(region.width).toInt()},${kotlin.math.round(region.height).toInt()}"

    private fun blockRectKeys(block: TranslationBlock): List<String> =
        (block.sourceRegions.ifEmpty { listOf(TranslationRegion(block.x, block.y, block.width, block.height)) })
            .map(::rectKey)

    private fun orderedPairKey(k1: String, k2: String): Pair<String, String> =
        if (k1 <= k2) k1 to k2 else k2 to k1

    private fun hasRecordedBarrier(
        a: TranslationBlock,
        b: TranslationBlock,
        barrierPairs: Set<Pair<String, String>>?,
    ): Boolean {
        if (a.serverPanel != null && b.serverPanel != null && a.serverPanel != b.serverPanel) return true
        if (barrierPairs.isNullOrEmpty()) return false
        val keysA = blockRectKeys(a)
        val keysB = blockRectKeys(b)
        for (ka in keysA) {
            for (kb in keysB) {
                if (orderedPairKey(ka, kb) in barrierPairs) return true
            }
        }
        return false
    }

    private fun applyServerBalloons(blocks: List<TranslationBlock>, balloons: List<OcrBalloon>, width: Int, height: Int) {
        for (block in blocks) {
            val index = ServerBalloonGeometry.balloonOf(block, balloons)
            if (index == null) {
                keepLayoutAtLeastTextSize(block)
                continue
            }
            val layout = ServerBalloonGeometry.layout(
                balloons[index],
                width.toFloat(),
                height.toFloat(),
            ) ?: continue
            if (isGutterNotBalloon(block, layout.region)) {
                layoutAroundText(block, width.toFloat())
                continue
            }
            val balloon = balloons[index]
            block.layoutRegion = layout.region
            if (balloon.kind == "caixa") {
                block.contourLeftFractions = emptyList()
                block.contourRightFractions = emptyList()
            } else {
                block.contourLeftFractions = layout.leftFractions
                block.contourRightFractions = layout.rightFractions
            }
            block.balloonDetected = true
            val region = layout.region
            if (region.x > block.x + 1f || region.y > block.y + 1f ||
                region.x + region.width < block.x + block.width - 1f || region.y + region.height < block.y + block.height - 1f
            ) {
                val left = minOf(region.x, block.x)
                val top = minOf(region.y, block.y)
                val right = maxOf(region.x + region.width, block.x + block.width)
                val bottom = maxOf(region.y + region.height, block.y + block.height)
                val grown = TranslationRegion(left, top, right - left, bottom - top)
                block.layoutRegion = grown
                val left2 = block.contourLeftFractions
                val right2 = block.contourRightFractions
                if (left2.size >= 3 && left2.size == right2.size) {
                    val (l, r) = regrowContour(left2, right2, region, grown, block)
                    block.contourLeftFractions = l
                    block.contourRightFractions = r
                } else {
                    block.contourLeftFractions = emptyList()
                    block.contourRightFractions = emptyList()
                }
            }
            balloon.backgroundColor?.let { bg ->
                block.backgroundColor = bg
                block.foregroundColor = readableTextColor(bg, balloon.textColor)
            }
            if (block.regionType == TranslationBlock.REGION_TYPE_SFX || block.regionType == TranslationBlock.REGION_TYPE_LABEL) {
                block.regionType = TranslationBlock.REGION_TYPE_DIALOGUE
            }
            when (balloon.kind) {
                "grito" -> block.regionType = TranslationBlock.REGION_TYPE_SHOUT
                "caixa" -> block.regionType = TranslationBlock.REGION_TYPE_CAPTION
            }
            block.geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION
        }
    }

    private fun coverOriginalText(blocks: List<TranslationBlock>) {
        for (block in blocks) {
            if (!block.balloonDetected || block.captionOnly) continue
            val layout = block.layoutRegion ?: continue
            if (layout.x <= block.x + 1f && layout.y <= block.y + 1f &&
                layout.x + layout.width >= block.x + block.width - 1f && layout.y + layout.height >= block.y + block.height - 1f
            ) {
                continue
            }
            val left = minOf(layout.x, block.x)
            val top = minOf(layout.y, block.y)
            val grown = TranslationRegion(
                left,
                top,
                maxOf(layout.x + layout.width, block.x + block.width) - left,
                maxOf(layout.y + layout.height, block.y + block.height) - top,
            )
            val l = block.contourLeftFractions
            val r = block.contourRightFractions
            if (l.size >= 3 && l.size == r.size) {
                val (nl, nr) = regrowContour(l, r, layout, grown, block)
                block.contourLeftFractions = nl
                block.contourRightFractions = nr
            }
            block.layoutRegion = grown
        }
    }

    private fun regrowContour(
        left: List<Float>,
        right: List<Float>,
        from: TranslationRegion,
        to: TranslationRegion,
        text: TranslationBlock,
    ): Pair<List<Float>, List<Float>> {
        val n = left.size
        val newLeft = ArrayList<Float>(n)
        val newRight = ArrayList<Float>(n)
        for (j in 0 until n) {
            val y = to.y + (j + 0.5f) / n * to.height
            val k = kotlin.math.round(((y - from.y) / from.height.coerceAtLeast(1f)) * n - 0.5f)
                .toInt()
                .coerceIn(0, n - 1)
            var lx = from.x + left[k] * from.width
            var rx = from.x + right[k] * from.width
            if (y >= text.y && y <= text.y + text.height) {
                lx = minOf(lx, text.x)
                rx = maxOf(rx, text.x + text.width)
            }
            val w = to.width.coerceAtLeast(1f)
            newLeft += ((lx - to.x) / w).coerceIn(0f, 1f)
            newRight += ((rx - to.x) / w).coerceIn(0f, 1f)
        }
        return newLeft to newRight
    }

    private fun isGutterNotBalloon(block: TranslationBlock, region: TranslationRegion): Boolean {
        if (block.height <= 0f || region.width <= 0f) return false
        val tallBand = region.height > region.width * 1.6f
        val farTallerThanText = region.height > block.height * 3.5f && region.height > block.width * 1.5f
        return tallBand && farTallerThanText
    }

    private fun keepAsidesInPlace(blocks: List<TranslationBlock>, pageWidth: Float) {
        for (aside in blocks) {
            val balloon = aside.serverBalloon ?: continue
            val host = blocks.firstOrNull {
                it !== aside && it.serverBalloon == balloon && it.text.length > aside.text.length
            } ?: continue
            if (!TranslationBlockGrouper.differentLetteringCase(host.text, aside.text)) continue
            val padX = aside.width * 0.08f
            val padY = aside.height * 0.08f
            val left = (aside.x - padX).coerceAtLeast(0f)
            val right = (aside.x + aside.width + padX).coerceAtMost(pageWidth)
            aside.layoutRegion = TranslationRegion(left, aside.y - padY, right - left, aside.height + 2 * padY)
            aside.contourLeftFractions = emptyList()
            aside.contourRightFractions = emptyList()
        }
    }

    private fun layoutAroundText(block: TranslationBlock, pageWidth: Float) {
        val padX = block.width * 0.15f
        val padY = block.height * 0.2f
        val left = (block.x - padX).coerceAtLeast(0f)
        val right = (block.x + block.width + padX).coerceAtMost(pageWidth)
        block.layoutRegion = TranslationRegion(left, block.y - padY, right - left, block.height + 2 * padY)
        block.contourLeftFractions = emptyList()
        block.contourRightFractions = emptyList()
        block.balloonDetected = false
    }

    private fun applyServerLineStyles(blocks: List<TranslationBlock>, lines: List<OcrTextBlock>) {
        val styled = lines.filter { it.textColor != null || it.outlineColor != null || it.outlineWidth != null }
        if (styled.isEmpty()) return
        for (block in blocks) {
            val sources = block.sourceRegions.ifEmpty { listOf(TranslationRegion(block.x, block.y, block.width, block.height)) }
            val mine = styled.filter { line ->
                val cx = line.x + line.width / 2f
                val cy = line.y + line.height / 2f
                sources.any { cx in it.x..(it.x + it.width) && cy in it.y..(it.y + it.height) }
            }
            if (mine.isEmpty()) continue
            val text = mine.mapNotNull { it.textColor }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            val outline = mine.mapNotNull { it.outlineColor }.groupingBy { it }.eachCount().maxByOrNull { it.value }?.key
            val bg = block.backgroundColor
            if (text != null) {
                block.foregroundColor = snapInk(if (bg != null) readableTextColor(bg, text) else text)
            }
            if (outline != null) block.outlineColor = snapInk(outline)
            val widths = mine.mapNotNull { it.outlineWidth }.sorted()
            if (widths.isNotEmpty()) block.outlineWidthPx = widths[widths.size / 2]
        }
    }

    private fun applyServerLineHints(blocks: List<TranslationBlock>, lines: List<OcrTextBlock>) {
        val hinted = lines.filter { it.soundEffect || it.fontStyle != null || it.gradientTop != null || it.caption }
        if (hinted.isEmpty()) return
        for (block in blocks) {
            val sources = block.sourceRegions.ifEmpty { listOf(TranslationRegion(block.x, block.y, block.width, block.height)) }
            val mine = lines.filter { line ->
                val cx = line.x + line.width / 2f
                val cy = line.y + line.height / 2f
                sources.any { cx in it.x..(it.x + it.width) && cy in it.y..(it.y + it.height) }
            }
            if (mine.isEmpty()) continue
            if (mine.count { it.caption } * 2 > mine.size) {
                block.captionOnly = true
                block.aotPatchBase64 = null
                block.aotPatchRegion = null
            }
            if (mine.count { it.soundEffect } * 2 > mine.size) {
                block.fontStyle = SERVER_SFX
                block.regionType = TranslationBlock.REGION_TYPE_SFX
            } else {
                block.fontStyle = mine.mapNotNull { it.fontStyle }.filter { it != SERVER_SFX }
                    .groupingBy { it }.eachCount().maxByOrNull { it.value }?.key ?: block.fontStyle
            }
            val ordered = mine.sortedBy { it.y }
            block.gradientTopColor = ordered.firstNotNullOfOrNull { it.gradientTop }
            block.gradientBottomColor = ordered.lastOrNull { it.gradientBottom != null }?.gradientBottom
        }
    }

    private fun snapInk(c: Int): Int {
        val r = (c shr 16) and 0xFF
        val g = (c shr 8) and 0xFF
        val b = c and 0xFF
        if (maxOf(r, g, b) - minOf(r, g, b) > 40) return c
        val luma = 0.299f * r + 0.587f * g + 0.114f * b
        return when {
            luma < 90f -> 0xFF000000.toInt()
            luma > 170f -> 0xFFFFFFFF.toInt()
            else -> c
        }
    }

    private fun readableTextColor(background: Int, text: Int?): Int {
        fun luma(c: Int) = 0.299f * ((c shr 16) and 0xFF) + 0.587f * ((c shr 8) and 0xFF) + 0.114f * (c and 0xFF)
        if (text != null && kotlin.math.abs(luma(text) - luma(background)) >= 150f) return text
        return if (luma(background) < 128f) 0xFFFFFFFF.toInt() else 0xFF000000.toInt()
    }

    private fun keepLayoutAtLeastTextSize(block: TranslationBlock) {
        val layout = block.layoutRegion ?: return
        if (layout.width >= block.width && layout.height >= block.height) return
        val left = minOf(layout.x, block.x)
        val top = minOf(layout.y, block.y)
        val right = maxOf(layout.x + layout.width, block.x + block.width)
        val bottom = maxOf(layout.y + layout.height, block.y + block.height)
        block.layoutRegion = TranslationRegion(left, top, right - left, bottom - top)
        block.contourLeftFractions = emptyList()
        block.contourRightFractions = emptyList()
    }

    private fun createSpeechBubbleAnalyzer(
        bitmap: Bitmap,
        pageWidth: Int,
        pageHeight: Int,
        sourceRegions: List<TranslationRegion>,
        instanceScope: String = "page",
        precomputedBubbleMask: eu.kanade.translation.recognizer.BubblePopMask? = null,
        precomputedYoloMap: eu.kanade.translation.recognizer.YoloBubbleMap? = null,
    ): SpeechBubbleAnalyzer {
        val bubbleMask = precomputedBubbleMask ?: if (sourceRegions.isNotEmpty() && OcrModelManager.isBubblePopInstalled(context)) {
            bubblePopDetector.detect(bitmap)
        } else {
            null
        }
        val yoloMap = precomputedYoloMap ?: if (sourceRegions.size >= 4 && OcrModelManager.isYoloBubbleInstalled(context)) {
            yoloBubbleDetector.detect(bitmap, pageWidth, pageHeight)
        } else {
            null
        }
        return SpeechBubbleAnalyzer(
            bitmap = bitmap,
            pageWidth = pageWidth,
            pageHeight = pageHeight,
            textRegions = sourceRegions,
            bubblePopMask = bubbleMask,
            useBubblePopCleanupMask = translationPreferences.textCleanupEngine().get() ==
                TranslationPreferences.TEXT_CLEANUP_BUBBLE_POP_AOT,
            bubblePopInstanceScope = instanceScope,
        ).apply { setYoloBubbleMap(yoloMap) }
    }

    private fun expandMlKitFragmentsForBalloonSegmentation(block: OcrTextBlock): List<OcrTextBlock> {
        if (block.fragments.size <= 1 || block.dbnetCleanupMask != null) return listOf(block)
        val fragments = block.fragments.filter { it.text.isNotBlank() && it.width > 0f && it.height > 0f }
        if (fragments.size <= 1) return listOf(block)
        return fragments.map { fragment ->
            OcrTextBlock(
                text = fragment.text,
                x = fragment.x,
                y = fragment.y,
                width = fragment.width,
                height = fragment.height,
                symbolWidth = fragment.symbolWidth,
                symbolHeight = fragment.symbolHeight,
                angle = fragment.angle,
                confidence = block.confidence,
            )
        }
    }

    private fun analyzeTranslationBlocks(blocks: List<TranslationBlock>, analyzer: SpeechBubbleAnalyzer) {
        blocks.forEach { block ->
            applyBubbleAnalysis(block, analyzer.analyze(block))
        }
    }

    private fun applyBubbleAnalysis(
        block: TranslationBlock,
        analysis: eu.kanade.translation.recognizer.SpeechBubbleAnalysis,
    ) {
        block.cleanupRegion = analysis.cleanupRegion
        block.layoutRegion = analysis.layoutRegion
        block.backgroundColor = analysis.backgroundColor
        block.foregroundColor = analysis.foregroundColor
        block.balloonDetected = analysis.balloonDetected
        block.regionType = analysis.regionType
        block.contourLeftFractions = analysis.contourLeftFractions
        block.contourRightFractions = analysis.contourRightFractions
        block.bubblePopCleanupMask = analysis.cleanupMask
        block.balloonInstanceRegions = analysis.balloonInstanceRegions
        block.balloonInstanceKeys = analysis.balloonInstanceKeys
        block.geometryVersion = CURRENT_TRANSLATION_GEOMETRY_VERSION
    }

    private suspend fun materializeDownloadedChapterPages(
        translation: Translation,
        selectedOcrType: OcrEngineType,
        translationMangaDir: UniFile,
        chapterPages: ChapterPages,
        pages: Map<String, PageTranslation>,
    ) {
        val chapterDir = renderedStore.getOrCreateChapterDir(
            mangaTranslationDir = translationMangaDir,
            chapterName = translation.chapter.name,
            chapterScanlator = translation.chapter.scanlator,
        ) ?: return
        val font = TranslationFont.fromPreferenceValue(translationPreferences.translationFont().get())
        val options = TranslatedPageRenderer.RenderOptions(
            font = font,
            fontPerBalloonType = runCatching { translationPreferences.fontPerBalloonType().get() }.getOrDefault(true),
            contourFitting = runCatching { translationPreferences.balloonContourFitting().get() }.getOrDefault(true),
            blendLettering = runCatching { translationPreferences.blendLetteringIntoArt().get() }.getOrDefault(false),
        )
        val total = chapterPages.pages.size.coerceAtLeast(1)
        val existingManifest = renderedStore.readManifest(chapterDir)
        val manifestPages = (existingManifest?.pages.orEmpty()).toMutableMap()
        val scratchDir = File(context.cacheDir, "nox-prerender-${translation.chapter.id}").apply {
            deleteRecursively()
            mkdirs()
        }
        val memSnap = TranslationConcurrencyController.captureSnapshot(context)
        val availCores = Runtime.getRuntime().availableProcessors().coerceAtLeast(2)
        val renderPermits = Semaphore(
            when {
                memSnap.isLowRamDevice || memSnap.totalMemBytes < 2_400L * 1024 * 1024 -> 1
                memSnap.totalMemBytes >= 3_600L * 1024 * 1024 -> (availCores / 2).coerceIn(3, 6)
                else -> 2
            },
        )
        val archiveReadMutex = Mutex()
        val manifestMutex = Mutex()
        val completedCount = AtomicInteger(0)
        try {
            try {
                supervisorScope {
                    chapterPages.pages.mapIndexed { pageIndex, (fileName, streamFn) ->
                        async(Dispatchers.Default) {
                            coroutineContext.ensureActive()
                            val pageTranslation = pages[fileName]
                            val hasRenderable = pageTranslation != null && pageTranslation.blocks.any {
                                normalizeTranslationText(it.translation).isNotEmpty() || (it.eraseOnly && !it.aotPatchBase64.isNullOrBlank())
                            }
                            if (!hasRenderable) {
                                manifestMutex.withLock {
                                    manifestPages[fileName] = RenderedPageEntry(
                                        pageKey = fileName,
                                        pageIndex = pageIndex,
                                        state = RenderedPageState.COMPLETED,
                                        renderedFileName = null,
                                        blocksTotal = 0,
                                        blocksRendered = 0,
                                    )
                                }
                                translation.updateProgress(
                                    stage = TranslationStage.FINALIZING,
                                    completedPages = completedCount.incrementAndGet().coerceAtMost(total),
                                    totalPages = total,
                                )
                                return@async
                            }

                            renderPermits.withPermit {
                                coroutineContext.ensureActive()
                                val tmpInput = File(scratchDir, "src-$pageIndex.img")
                                try {
                                    withContext(Dispatchers.IO) {
                                        archiveReadMutex.withLock {
                                            streamFn().use { input -> tmpInput.outputStream().use { out -> input.copyTo(out) } }
                                        }
                                    }
                                    val renderResult = TranslatedPageRenderer.renderPage(
                                        context = context,
                                        openSourceStream = { tmpInput.inputStream() },
                                        page = pageTranslation!!,
                                        options = options,
                                    )
                                    if (renderResult != null) {
                                        try {
                                            val entry = withContext(Dispatchers.IO) {
                                                renderedStore.commitRenderedBitmap(
                                                    chapterDir = chapterDir,
                                                    pageKey = fileName,
                                                    pageIndex = pageIndex,
                                                    bitmap = renderResult.bitmap,
                                                    blocksTotal = renderResult.blocksTotal,
                                                    blocksRendered = renderResult.blocksRendered,
                                                )
                                            }
                                            manifestMutex.withLock { manifestPages[fileName] = entry }
                                        } finally {
                                            renderResult.bitmap.recycle()
                                        }
                                    } else {
                                        manifestMutex.withLock {
                                            manifestPages[fileName] = RenderedPageEntry(
                                                pageKey = fileName,
                                                pageIndex = pageIndex,
                                                state = RenderedPageState.FAILED,
                                                errorReason = "Falha ao decodificar página para rasterização",
                                            )
                                        }
                                    }
                                } catch (cancelled: CancellationException) {
                                    manifestMutex.withLock {
                                        manifestPages[fileName] = RenderedPageEntry(
                                            pageKey = fileName,
                                            pageIndex = pageIndex,
                                            state = RenderedPageState.CANCELLED,
                                        )
                                    }
                                    throw cancelled
                                } catch (err: Throwable) {
                                    logcat(LogPriority.WARN, err) {
                                        "Pre-rendering failed on page=$fileName (${err::class.simpleName}); overlay fallback retained"
                                    }
                                    manifestMutex.withLock {
                                        manifestPages[fileName] = RenderedPageEntry(
                                            pageKey = fileName,
                                            pageIndex = pageIndex,
                                            state = RenderedPageState.FAILED,
                                            errorReason = err::class.simpleName,
                                        )
                                    }
                                } finally {
                                    tmpInput.delete()
                                }
                                translation.updateProgress(
                                    stage = TranslationStage.FINALIZING,
                                    completedPages = completedCount.incrementAndGet().coerceAtMost(total),
                                    totalPages = total,
                                )
                            }
                        }
                    }.awaitAll()
                }
            } catch (cancelled: CancellationException) {
                renderedStore.writeManifest(
                    chapterDir,
                    TranslatedChapterManifest(
                        sourceLanguage = translation.fromLang.code,
                        targetLanguage = translation.toLang.code,
                        translatorEngine = TextTranslators.fromPref(translationPreferences.translationEngine()).name,
                        ocrEngine = selectedOcrType.name,
                        fontId = font.preferenceValue,
                        pages = manifestPages.toMap(),
                    ),
                )
                throw cancelled
            }
            renderedStore.writeManifest(
                chapterDir,
                TranslatedChapterManifest(
                    sourceLanguage = translation.fromLang.code,
                    targetLanguage = translation.toLang.code,
                    translatorEngine = TextTranslators.fromPref(translationPreferences.translationEngine()).name,
                    ocrEngine = selectedOcrType.name,
                    fontId = font.preferenceValue,
                    pages = manifestPages.toMap(),
                ),
            )
        } finally {
            scratchDir.deleteRecursively()
        }
    }

    private fun isTranslatableBlock(block: TranslationBlock): Boolean {
        return TranslationRecoveryPolicy.isTranslatable(block)
    }

    private fun decodeAnalysisBitmap(
        file: UniFile,
        width: Int,
        height: Int,
        maxAnalysisPixels: Long = MAX_ANALYSIS_PIXELS,
    ): Bitmap? = runCatching {
        var sampleSize = 1
        while (true) {
            val sampledPixels = (width / sampleSize).toLong() * (height / sampleSize).toLong()
            val nextSampleSize = sampleSize * 2
            if (sampledPixels <= maxAnalysisPixels || width / nextSampleSize < MIN_ANALYSIS_WIDTH) break
            sampleSize = nextSampleSize
        }
        val options = BitmapFactory.Options().apply {
            inPreferredConfig = Bitmap.Config.RGB_565
            inSampleSize =
                sampleSize
        }
        file.openInputStream().use { BitmapFactory.decodeStream(it, null, options) }
    }.getOrNull()

    internal fun isLikelySoundEffect(block: TranslationBlock, pageWidth: Int, pageHeight: Int): Boolean =
        Companion.isLikelySoundEffect(block, pageWidth, pageHeight)

    private fun getChapterPages(chapterPath: UniFile): ChapterPages {
        if (chapterPath.isFile) {
            val reader = chapterPath.archiveReader(context)
            try {
                val pages = reader.useEntries { entries ->
                    entries.filter { it.isFile && ImageUtil.isImage(it.name) { reader.getInputStream(it.name)!! } }
                        .sortedWith { f1, f2 -> f1.name.compareToCaseInsensitiveNaturalOrder(f2.name) }
                        .map { entry -> Pair(entry.name) { reader.getInputStream(entry.name)!! } }.toList()
                }
                return ChapterPages(pages, reader)
            } catch (error: Throwable) {
                reader.close()
                throw error
            }
        } else {
            val pages = chapterPath.listFiles()!!.filter { ImageUtil.isImage(it.name) }
                .sortedWith { f1, f2 -> (f1.name.orEmpty()).compareToCaseInsensitiveNaturalOrder(f2.name.orEmpty()) }
                .map { entry -> Pair(entry.name!!) { entry.openInputStream() } }.toList()
            return ChapterPages(pages)
        }
    }

    private class ChapterPages(
        val pages: List<Pair<String, () -> InputStream>>,
        private val closeable: Closeable? = null,
    ) : Closeable {
        override fun close() {
            closeable?.close()
        }
    }

    private fun areAllTranslationsFinished(): Boolean {
        val now = System.currentTimeMillis()
        return queueState.value.none {
            it.status.value <= Translation.State.TRANSLATING.value &&
                !isWaitingForFutureResume(it, now)
        }
    }

    private fun addToQueue(
        translation: Translation,
        origin: TranslationRequestOrigin = TranslationRequestOrigin.USER_ACTION,
    ) {
        synchronized(sessionLock) {
            if (_queueState.value.isEmpty() &&
                !isRunning
            ) {
                completedChaptersInSession = 0
                totalChaptersInSession = 0
            }
            totalChaptersInSession++
        }
        translation.status = Translation.State.QUEUE
        translation.updateProgress(
            stage = TranslationStage.QUEUED,
            completedPages = 0,
            totalPages = 0,
            progressPercent = null,
            resumeAtMs = null,
            detailMessage = null,
        )
        _queueState.update { it + translation }
        queueStore.upsert(
            PersistedTranslationJob(
                chapterId = translation.chapter.id,
                mangaId = translation.manga.id,
                mangaTitle = translation.manga.title,
                chapterName = translation.chapter.name,
                scanlator = translation.chapter.scanlator,
                sourceId = translation.source.id,
                fromLangName = translation.fromLang.name,
                toLangName = translation.toLang.name,
                origin = origin.name,
                state = PersistedTranslationState.PENDING,
            ),
        )
    }

    private fun removeFromQueue(translation: Translation) {
        autoResumeAttemptsByChapter.remove(translation.chapter.id)
        val isCompleted = translation.status == Translation.State.TRANSLATED ||
            translation.progress.stage == TranslationStage.COMPLETED
        _queueState.update {
            if (!isCompleted &&
                (translation.status == Translation.State.TRANSLATING || translation.status == Translation.State.QUEUE)
            ) {
                translation.status = Translation.State.NOT_TRANSLATED
                translation.updateProgress(TranslationStage.IDLE, 0, 0, null)
            }
            it - translation
        }
        if (!isCompleted) {
            queueStore.updateProgress(
                chapterId = translation.chapter.id,
                state = PersistedTranslationState.CANCELLED,
                resumeAtMs = null,
            )
        }
    }

    private inline fun removeFromQueueIf(predicate: (Translation) -> Boolean) {
        _queueState.update { queue ->
            val translations = queue.filter { predicate(it) }
            translations.forEach { translation ->
                autoResumeAttemptsByChapter.remove(translation.chapter.id)
                val isCompleted = translation.status == Translation.State.TRANSLATED ||
                    translation.progress.stage == TranslationStage.COMPLETED
                if (!isCompleted &&
                    (translation.status == Translation.State.TRANSLATING || translation.status == Translation.State.QUEUE)
                ) {
                    translation.status = Translation.State.NOT_TRANSLATED
                    translation.updateProgress(TranslationStage.IDLE, 0, 0, null)
                }
                if (!isCompleted) {
                    queueStore.updateProgress(
                        chapterId = translation.chapter.id,
                        state = PersistedTranslationState.CANCELLED,
                        resumeAtMs = null,
                    )
                }
            }
            queue - translations
        }
    }

    fun removeFromQueue(chapter: Chapter) {
        removeFromQueueIf { it.chapter.id == chapter.id }
    }
    fun removeFromQueue(manga: Manga) {
        removeFromQueueIf { it.manga.id == manga.id }
    }

    private fun internalClearQueue() {
        _queueState.update {
            it.forEach { translation ->
                if (translation.status == Translation.State.TRANSLATING ||
                    translation.status == Translation.State.QUEUE
                ) {
                    translation.status = Translation.State.NOT_TRANSLATED
                }
            }
            emptyList()
        }
        queueStore.clearPendingAndPaused()
        synchronized(sessionLock) {
            completedChaptersInSession = 0
            totalChaptersInSession = 0
        }
        notifier.dismissProgress()
    }

    fun onWorkerFinished() {
        synchronized(sessionLock) {
            completedChaptersInSession = 0
            totalChaptersInSession = _queueState.value.count { it.status == Translation.State.ERROR }
        }
        if (!isPaused) releaseOcrEngineAsync()
        notifier.dismissProgress()
    }

    private fun releaseOcrEngineAsync() {
        scope.launch {
            try {
                ocrEngineManager.release()
            } catch (error: Throwable) {
                logcat(LogPriority.ERROR, error)
            }
            if (activeInpaintJobs.get() == 0) {
                try {
                    aotInpaintClient.close()
                } catch (error: Throwable) {
                    logcat(LogPriority.ERROR, error)
                }
            }
        }
    }

    private fun currentSessionTotal(): Int = synchronized(sessionLock) {
        totalChaptersInSession.coerceAtLeast(completedChaptersInSession + 1)
    }

    private fun elapsedMs(startNanos: Long): Long = (System.nanoTime() - startNanos) / NANOS_PER_MILLISECOND

    internal companion object {
        const val NANOS_PER_MILLISECOND = 1_000_000L
        const val MAX_ANALYSIS_PIXELS = 4_000_000L
        const val LIVE_MAX_ANALYSIS_PIXELS = 1_600_000L
        private const val OFFLINE_EXTRA_DETECTOR_HEAP_CAP_MB = 300L
        private const val OFFLINE_TIGHT_HEAP_MB = 280L
        private const val OFFLINE_TRIM_HEAP_MB = 320L
        const val MIN_ANALYSIS_WIDTH = 128
        const val WARM_OCR_MIN_AVAIL_BYTES = 600L * 1024L * 1024L
        const val PC_SERVER_PAGES_IN_FLIGHT = 3
        const val GLOSSARY_SEED_MAX_WAIT_MS = 3_000L
        val GLOSSARY_LLM_ENGINES = setOf(
            TextTranslators.GEMINI,
            TextTranslators.GROQ,
            TextTranslators.GROK,
            TextTranslators.DEEPSEEK,
            TextTranslators.CUSTOM_OPENAI,
        )
        const val MAX_AUTO_RESUME_ATTEMPTS = 3
        internal const val MIN_PARALLEL_PAGES = TranslationConcurrencyController.MIN_PARALLEL_PAGES
        internal const val MAX_PARALLEL_PAGES = TranslationConcurrencyController.MAX_PARALLEL_PAGES

        internal fun isLikelySoundEffect(block: TranslationBlock, pageWidth: Int, pageHeight: Int): Boolean {
            if (block.balloonDetected) return false
            if (block.regionType == TranslationBlock.REGION_TYPE_SFX) return true
            if (eu.kanade.translation.recognizer.SpeechBubbleAnalyzer.isTrueLexicalSfx(block.text)) return true
            val trimmed = block.text.trim()
            val singleToken = trimmed.isNotEmpty() && !trimmed.any(Char::isWhitespace)
            if (kotlin.math.abs(block.angle) >= 8f && singleToken && !trimmed.contains('?')) {
                val letters = trimmed.filter(Char::isLetter)
                val hasElongatedVowel = Regex("""(?i)([aeiouy])\1""").containsMatchIn(letters)
                if (trimmed.endsWith("...") || trimmed.endsWith("…") || hasElongatedVowel) {
                    return true
                }
            }
            return false
        }

        internal fun isLikelyFragmentedArtworkNoise(block: TranslationBlock): Boolean {
            val trimmed = block.text.trim()
            if (trimmed.isEmpty()) return true
            val alnum = trimmed.count(Char::isLetterOrDigit)
            if (alnum == 0) return true
            if (block.width < 22f && block.height < 22f && alnum <= 3) return true
            if (block.balloonDetected) return false
            if (trimmed.any { it in "?!…" }) return false
            if (alnum > 9) return false
            val words = trimmed.split(Regex("\\s+")).filter { it.any(Char::isLetterOrDigit) }
            if (words.size >= 2 && words.all { it.length <= 3 }) return true
            if (words.size == 1) {
                val tok = words[0]
                if (alnum <= 3 && tok.any(Char::isLowerCase)) return true
                // Mixed CJK/Hangul/Kana + ASCII Latin token outside balloons (e.g. artwork edge hallucination)
                val hasAsciiLetter = tok.any { it in 'A'..'Z' || it in 'a'..'z' }
                val hasCjkOrKana = tok.any { ch ->
                    val blockUb = Character.UnicodeBlock.of(ch)
                    blockUb == Character.UnicodeBlock.CJK_UNIFIED_IDEOGRAPHS ||
                        blockUb == Character.UnicodeBlock.HIRAGANA ||
                        blockUb == Character.UnicodeBlock.KATAKANA ||
                        blockUb == Character.UnicodeBlock.HANGUL_SYLLABLES
                }
                if (hasAsciiLetter && hasCjkOrKana) return true
                // Pure Latin alphabetic single token (4+ chars) without a single vowel is non-speech noise/artwork
                val letters = tok.filter(Char::isLetter)
                if (letters.length >= 4 && letters.all { it.code < 128 } &&
                    letters.none { it.lowercaseChar() in "aeiouy" }
                ) {
                    return true
                }
            }
            return false
        }

        internal fun collapseRepeatedBalloonTranslation(text: String): String {
            val trimmed = text.trim()
            if (trimmed.length < 16) return trimmed
            fun normCmp(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
            val paras = trimmed.split(Regex("\\n+")).map { it.trim() }.filter { it.isNotEmpty() }
            if (paras.size >= 2) {
                val deduped = ArrayList<String>(paras.size)
                var prevNorm = ""
                for (p in paras) {
                    val curNorm = normCmp(p)
                    if (curNorm.length >= 8 && curNorm == prevNorm) continue
                    deduped += p
                    if (curNorm.isNotEmpty()) prevNorm = curNorm
                }
                if (deduped.size < paras.size) return deduped.joinToString("\n")
            }
            val sentences = trimmed.split(Regex("(?<=[.!?…])\\s+")).map { it.trim() }.filter { it.isNotEmpty() }
            if (sentences.size >= 2) {
                val deduped = ArrayList<String>(sentences.size)
                var prevNorm = ""
                for (s in sentences) {
                    val curNorm = normCmp(s)
                    if (curNorm.length >= 8 && curNorm == prevNorm) continue
                    deduped += s
                    if (curNorm.isNotEmpty()) prevNorm = curNorm
                }
                if (deduped.size < sentences.size) return deduped.joinToString(" ")
            }
            return trimmed
        }

        internal fun fixPantingAndEllipsisArtifacts(
            source: String,
            translated: String,
            toLang: TextTranslatorLanguage,
        ): String {
            var out = translated.trim()
            if (out.isEmpty()) return out
            val srcTrim = source.trim()
            val pantingMatch = Regex("(?i)^(h+a{2,}h*)([.…!~?\\s]*)$").matchEntire(srcTrim)
            if (pantingMatch != null && !srcTrim.contains("haha", ignoreCase = true)) {
                val isLaughTranslated = Regex("(?i)^(?:ha(?:ha)+|kkk+|rs(?:rs)+)\\b").containsMatchIn(out)
                if (isLaughTranslated) {
                    val trailing = pantingMatch.groupValues[2].trim()
                    val stem = if (srcTrim.first().isUpperCase() && srcTrim.filter(Char::isLetter).all(Char::isUpperCase)) {
                        "HAA"
                    } else if (srcTrim.first().isUpperCase()) {
                        "Haa"
                    } else {
                        "haa"
                    }
                    out = stem + trailing
                }
            }
            if (out.contains("..")) {
                out = out.replace(Regex("(?<![./\\\\])\\.\\.(?![./\\\\])"), "...")
            }
            if (toLang == TextTranslatorLanguage.PORTUGUESE) {
                if (Regex("(?iu)\\bE\\s*-\\s*RANK\\b").containsMatchIn(srcTrim)) {
                    val mostlyUpper = out.count(Char::isLetter).let { n -> n > 0 && out.count(Char::isUpperCase) * 2 >= n }
                    val rep = if (mostlyUpper) "RANK E" else "Rank E"
                    out = out.replace(
                        Regex("(?iu)\\b(?:n[ií]vel|classifica[cç][aã]o|categoria|ranque)\\s+eletr[oô]nic[oa]\\b"),
                        rep,
                    )
                }
                if (Regex("(?iu)^mornin(?:g|')\\b").containsMatchIn(srcTrim) &&
                    Regex("(?iu)^manh[aã](?![\\p{L}\\p{N}])").containsMatchIn(out)
                ) {
                    val isUpper = srcTrim.take(7).filter(Char::isLetter).let { it.isNotEmpty() && it.all(Char::isUpperCase) }
                    val rep = if (isUpper) "BOM DIA" else "Bom dia"
                    out = out.replaceFirst(Regex("(?iu)^manh[aã](?![\\p{L}\\p{N}])"), rep)
                }
            }
            return out
        }

        private val rpgRankRegex = Regex("(?i)\\b(EX|SSS|SS|[SABCDEFG][+-]?)\\s*-\\s*RANK\\b")
        private val rpgClassRegex = Regex("(?i)\\b(EX|SSS|SS|[SABCDEFG][+-]?)\\s*-\\s*CLASS\\b")

        internal fun normalizeRpgRanksForMt(text: String): String {
            if (!text.contains('-')) return text
            var out = rpgRankRegex.replace(text) { "Rank ${it.groupValues[1].uppercase()}" }
            out = rpgClassRegex.replace(out) { "Class ${it.groupValues[1].uppercase()}" }
            return out
        }

        private inline fun translateWithNormalizedRpgRanks(
            map: MutableMap<String, PageTranslation>,
            block: (MutableMap<String, PageTranslation>) -> Unit,
        ) {
            val saved = ArrayList<Pair<TranslationBlock, String>>()
            for (page in map.values) {
                for (b in page.blocks) {
                    val normalized = normalizeRpgRanksForMt(b.text)
                    if (normalized != b.text) {
                        saved += b to b.text
                        b.text = normalized
                    }
                }
            }
            try {
                block(map)
            } finally {
                for ((b, orig) in saved) b.text = orig
            }
        }

        internal fun deduplicateSameBalloonBlocks(blocks: List<TranslationBlock>): List<TranslationBlock> {
            if (blocks.size <= 1) return blocks
            fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}]+"), " ").trim()
            val cleaned = if (blocks.size >= 3) {
                val srcTokens = blocks.map { norm(it.text).split(' ').filter { t -> t.length >= 2 }.toSet() }
                val boxes = blocks.map { it.sourceRegion() }
                val areas = boxes.map { (it.width * it.height).coerceAtLeast(1f) }
                val drop = BooleanArray(blocks.size)
                for (i in blocks.indices) {
                    val p = boxes[i]
                    val pArea = areas[i]
                    val pTokens = srcTokens[i]
                    if (pTokens.size < 2) continue
                    val distinct = mutableListOf<Int>()
                    for (j in blocks.indices) {
                        if (i == j || areas[j] >= pArea * 0.55f) continue
                        val c = boxes[j]
                        val ovW = (minOf(p.x + p.width, c.x + c.width) - maxOf(p.x, c.x)).coerceAtLeast(0f)
                        val ovH = (minOf(p.y + p.height, c.y + c.height) - maxOf(p.y, c.y)).coerceAtLeast(0f)
                        if ((ovW * ovH) / areas[j] < 0.55f) continue
                        val clashes = distinct.any { dj ->
                            val d = boxes[dj]
                            val iw = (minOf(c.x + c.width, d.x + d.width) - maxOf(c.x, d.x)).coerceAtLeast(0f)
                            val ih = (minOf(c.y + c.height, d.y + d.height) - maxOf(c.y, d.y)).coerceAtLeast(0f)
                            val inter = iw * ih
                            val union = (areas[j] + areas[dj] - inter).coerceAtLeast(1f)
                            inter / union >= 0.20f
                        }
                        if (!clashes) distinct += j
                    }
                    if (distinct.size < 2) continue
                    val sumChildArea = distinct.sumOf { areas[it].toDouble() }.toFloat()
                    if (sumChildArea > pArea * 0.85f) continue
                    val covered = distinct.flatMapTo(HashSet()) { srcTokens[it] }
                    val tokenRatio = pTokens.count { it in covered }.toFloat() / pTokens.size.toFloat()
                    // Catch cross-panel composite boxes even when merged punctuation/spacing diluted tokens,
                    // as long as >=2 non-overlapping child blocks sit cleanly inside the giant parent box.
                    val childSpanRatio = sumChildArea / pArea
                    if (tokenRatio >= 0.30f || (distinct.size >= 2 && childSpanRatio in 0.12f..0.72f && pTokens.size >= 3)) {
                        drop[i] = true
                    }
                }
                if (drop.any { it }) blocks.filterIndexed { idx, _ -> !drop[idx] } else blocks
            } else {
                blocks
            }
            val sorted = cleaned.sortedWith(
                compareByDescending<TranslationBlock> { it.balloonDetected }
                    .thenByDescending { b ->
                        val trLen = b.translation.count(Char::isLetterOrDigit)
                        val srcLen = b.text.count(Char::isLetterOrDigit)
                        trLen * 3 + srcLen
                    },
            )
            val kept = mutableListOf<TranslationBlock>()
            for (cand in sorted) {
                val cSrc = norm(cand.text)
                val cTr = norm(cand.translation)
                val cLayout = cand.layoutRegion ?: cand.sourceRegion()
                val dupIdx = kept.indexOfFirst { ex ->
                    val eLayout = ex.layoutRegion ?: ex.sourceRegion()
                    val ovW = (minOf(eLayout.x + eLayout.width, cLayout.x + cLayout.width) - maxOf(eLayout.x, cLayout.x)).coerceAtLeast(0f)
                    val ovH = (minOf(eLayout.y + eLayout.height, cLayout.y + cLayout.height) - maxOf(eLayout.y, cLayout.y)).coerceAtLeast(0f)
                    val minArea = minOf(eLayout.width * eLayout.height, cLayout.width * cLayout.height).coerceAtLeast(1f)
                    val layoutOverlap = (ovW * ovH) / minArea
                    val cSrcBox = cand.sourceRegion()
                    val eSrcBox = ex.sourceRegion()
                    val cSrcArea = (cSrcBox.width * cSrcBox.height).coerceAtLeast(1f)
                    fun boxContainedRatio(box: eu.kanade.translation.model.TranslationRegion): Float {
                        val sOvW = (minOf(box.x + box.width, cSrcBox.x + cSrcBox.width) - maxOf(box.x, cSrcBox.x)).coerceAtLeast(0f)
                        val sOvH = (minOf(box.y + box.height, cSrcBox.y + cSrcBox.height) - maxOf(box.y, cSrcBox.y)).coerceAtLeast(0f)
                        return (sOvW * sOvH) / cSrcArea
                    }
                    val eLineBoxes = ex.sourceRegions.ifEmpty { listOf(eSrcBox) }
                    val unionSrcContained = boxContainedRatio(eSrcBox)
                    val lineSrcContained = eLineBoxes.maxOf(::boxContainedRatio)
                    val sumLineSrcContained = eLineBoxes.sumOf { boxContainedRatio(it).toDouble() }
                        .toFloat()
                        .coerceAtMost(1f)
                    val cAlnum = cand.text.count(Char::isLetterOrDigit)
                    val eAlnum = ex.text.count(Char::isLetterOrDigit)
                    val isContainedSliceDup = unionSrcContained >= 0.85f &&
                        sumLineSrcContained >= 0.65f &&
                        cAlnum > 0 &&
                        cAlnum < (eAlnum * 0.65f)
                    val isShorterContainedFrag = (unionSrcContained >= 0.70f && cAlnum > 0 && cAlnum < (eAlnum * 0.65f)) ||
                        isContainedSliceDup
                    val sharedInstance = (cand.balloonInstanceKeys.isNotEmpty() && cand.balloonInstanceKeys.any { it in ex.balloonInstanceKeys }) ||
                        (cand.balloonCompartmentId != null && cand.balloonCompartmentId == ex.balloonCompartmentId)
                    val horizOverlap = (minOf(eSrcBox.x + eSrcBox.width, cSrcBox.x + cSrcBox.width) - maxOf(eSrcBox.x, cSrcBox.x)).coerceAtLeast(0f)
                    val minSrcW = minOf(eSrcBox.width, cSrcBox.width).coerceAtLeast(1f)
                    val vertGap = maxOf(cSrcBox.y - (eSrcBox.y + eSrcBox.height), eSrcBox.y - (cSrcBox.y + cSrcBox.height)).coerceAtLeast(0f)
                    val lineStep = maxOf(ex.symHeight, cand.symHeight, 12f)
                    val verticallyStackedSameBalloon = ex.balloonDetected &&
                        cand.balloonDetected &&
                        (horizOverlap / minSrcW >= 0.35f || layoutOverlap >= 0.15f) &&
                        vertGap <= lineStep * 3.8f
                    val eSrc = norm(ex.text)
                    val eTr = norm(ex.translation)
                    val sameOrSubSrc = cSrc.isNotEmpty() && (eSrc == cSrc || (cSrc.length >= 4 && eSrc.contains(cSrc)))
                    val sameOrSubTr = cTr.isNotEmpty() && (eTr == cTr || (cTr.length >= 4 && eTr.contains(cTr)))
                    val highTranslationTokenOverlap = run {
                        val cTokens = cTr.split(' ').filter { it.length >= 2 }.toSet()
                        val eTokens = eTr.split(' ').filter { it.length >= 2 }.toSet()
                        cTokens.isNotEmpty() && eTokens.isNotEmpty() &&
                            (cTokens.intersect(eTokens).size.toFloat() / cTokens.size.toFloat()) >= 0.75f
                    }
                    val highSourceTokenOverlap = run {
                        val cTokens = cSrc.split(' ').filter { it.length >= 2 }.toSet()
                        val eTokens = eSrc.split(' ').filter { it.length >= 2 }.toSet()
                        cTokens.isNotEmpty() && eTokens.isNotEmpty() &&
                            (cTokens.intersect(eTokens).size.toFloat() / cTokens.size.toFloat()) >= 0.75f
                    }
                    val nonBalloonSwallowsBalloon = ex.balloonDetected && !cand.balloonDetected &&
                        (eSrc.length >= 4 && cSrc.contains(eSrc)) &&
                        (
                            layoutOverlap >= 0.35f ||
                                boxContainedRatio(eSrcBox) >= 0.25f ||
                                run {
                                    val sOvW = (minOf(eSrcBox.x + eSrcBox.width, cSrcBox.x + cSrcBox.width) - maxOf(eSrcBox.x, cSrcBox.x)).coerceAtLeast(0f)
                                    val sOvH = (minOf(eSrcBox.y + eSrcBox.height, cSrcBox.y + cSrcBox.height) - maxOf(eSrcBox.y, cSrcBox.y)).coerceAtLeast(0f)
                                    (sOvW * sOvH) / (eSrcBox.width * eSrcBox.height).coerceAtLeast(1f) >= 0.20f
                                }
                            )
                    if (nonBalloonSwallowsBalloon) return@indexOfFirst true
                    if (!sharedInstance &&
                        !verticallyStackedSameBalloon &&
                        layoutOverlap < 0.50f &&
                        !isShorterContainedFrag &&
                        !(layoutOverlap >= 0.35f && (sameOrSubTr || highTranslationTokenOverlap))
                    ) {
                        return@indexOfFirst false
                    }
                    sameOrSubSrc || sameOrSubTr || highTranslationTokenOverlap || highSourceTokenOverlap || isContainedSliceDup ||
                        (lineSrcContained >= 0.85f && cAlnum > 0 && cAlnum < (eAlnum * 0.65f))
                }
                if (dupIdx >= 0) {
                    val ex = kept[dupIdx]
                    if (ex.balloonDetected && !cand.balloonDetected) {
                        // Never let a giant non-balloon SFX composite pollute a confirmed balloon's cleanup regions
                        continue
                    }
                    val mergedSources = (ex.sourceRegions.ifEmpty { listOf(ex.sourceRegion()) } +
                        cand.sourceRegions.ifEmpty { listOf(cand.sourceRegion()) }).distinct()
                    kept[dupIdx] = ex.copy(
                        sourceRegions = mergedSources,
                        cleanupRegion = ex.cleanupRegion ?: cand.cleanupRegion,
                    )
                } else {
                    kept += cand
                }
            }
            return kept
        }

        internal fun harmonizeDialogueCasing(blocks: List<TranslationBlock>) {
            val speech = blocks.filter {
                it.balloonDetected &&
                    !it.captionOnly &&
                    !it.eraseOnly &&
                    (it.regionType == TranslationBlock.REGION_TYPE_DIALOGUE || it.regionType == TranslationBlock.REGION_TYPE_SHOUT) &&
                    it.translation.any(Char::isLetter)
            }
            if (speech.isEmpty()) return
            val upperCount = speech.count { b ->
                val trLetters = b.translation.filter(Char::isLetter)
                val srcLetters = b.text.filter(Char::isLetter)
                (trLetters.isNotEmpty() && trLetters.count(Char::isUpperCase) >= trLetters.length * 0.80) ||
                    (srcLetters.isNotEmpty() && srcLetters.count(Char::isUpperCase) >= srcLetters.length * 0.78)
            }
            if (upperCount * 2 >= speech.size) {
                for (b in speech) {
                    val trLetters = b.translation.filter(Char::isLetter)
                    if (trLetters.isNotEmpty() && trLetters.any(Char::isLowerCase)) {
                        b.translation = b.translation.uppercase()
                    }
                    if (b.regionType == TranslationBlock.REGION_TYPE_DIALOGUE && b.fontStyle != null) {
                        b.fontStyle = null
                    }
                }
            }
        }

        internal fun ensureAllBalloonTextErased(
            blocks: MutableList<TranslationBlock>,
            droppedUntranslated: List<TranslationBlock>,
        ) {
            if (droppedUntranslated.isEmpty()) return
            for (frag in droppedUntranslated) {
                val fragRect = frag.sourceRegion()
                val fragLayout = frag.layoutRegion ?: fragRect
                val hostIdx = blocks.indexOfFirst { host ->
                    if (!host.balloonDetected || host.eraseOnly) return@indexOfFirst false
                    val hostLayout = host.layoutRegion ?: host.sourceRegion()
                    val sameInst = (frag.balloonInstanceKeys.isNotEmpty() && frag.balloonInstanceKeys.any { it in host.balloonInstanceKeys }) ||
                        (frag.balloonCompartmentId != null && frag.balloonCompartmentId == host.balloonCompartmentId)
                    val ovW = (minOf(hostLayout.x + hostLayout.width, fragLayout.x + fragLayout.width) - maxOf(hostLayout.x, fragLayout.x)).coerceAtLeast(0f)
                    val ovH = (minOf(hostLayout.y + hostLayout.height, fragLayout.y + fragLayout.height) - maxOf(hostLayout.y, fragLayout.y)).coerceAtLeast(0f)
                    val ovRatio = (ovW * ovH) / (fragLayout.width * fragLayout.height).coerceAtLeast(1f)
                    sameInst || ovRatio >= 0.25f
                }
                if (hostIdx >= 0) {
                    val host = blocks[hostIdx]
                    val merged = (host.sourceRegions.ifEmpty { listOf(host.sourceRegion()) } +
                        frag.sourceRegions.ifEmpty { listOf(fragRect) }).distinct()
                    blocks[hostIdx] = host.copy(sourceRegions = merged)
                } else {
                    blocks += frag.copy(eraseOnly = true, translation = "")
                }
            }
        }

        internal fun resolveEffectiveParallelPages(
            configured: Int,
            snapshot: TranslationConcurrencyController.DevicePressureSnapshot,
        ): Int = TranslationConcurrencyController.computeSafePermits(configured, snapshot)

        internal fun resolveEffectiveParallelPages(
            configured: Int,
            lowMemory: Boolean,
            availMemBytes: Long,
        ): Int {
            val snapshot = TranslationConcurrencyController.DevicePressureSnapshot(
                totalMemBytes = 8_192L * 1024L * 1024L,
                availMemBytes = availMemBytes,
                lowMemory = lowMemory,
                isLowRamDevice = false,
                heapUsedRatio = 0.25f,
                cpuCores = 8,
                thermalStatus = 0,
                lastTrimLevel = 0,
            )
            return TranslationConcurrencyController.computeSafePermits(configured, snapshot)
        }
    }
}

internal fun groupWithSelectiveReanalysis(
    blocks: MutableList<TranslationBlock>,
    strict: Boolean,
    readingOrderMode: Int,
    panelBarrier: ((TranslationBlock, TranslationBlock) -> Boolean)? = null,
    sameBalloon: ((TranslationBlock, TranslationBlock) -> Boolean?)? = null,
    analyzeBlocks: (List<TranslationBlock>) -> Unit,
): MutableList<TranslationBlock> {
    val preGroupInstances = Collections.newSetFromMap(IdentityHashMap<TranslationBlock, Boolean>()).apply {
        addAll(blocks)
    }
    val grouped = TranslationBlockGrouper.group(
        blocks = blocks,
        strict = strict,
        readingOrderMode = readingOrderMode,
        panelBarrier = panelBarrier,
        sameBalloon = sameBalloon,
    )
    val newlyMerged = grouped.filter { it !in preGroupInstances }
    if (newlyMerged.isNotEmpty()) {
        analyzeBlocks(newlyMerged)
    }
    return grouped
}

private const val SERVER_SFX = "sfx"
private const val SPEECH_MARKS = "'\u2019?"
private const val LIVE_PAGE_KEY = "_live_"
