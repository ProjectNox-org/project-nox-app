package eu.kanade.translation.live

import android.app.ActivityManager
import android.content.Context
import android.graphics.Bitmap
import android.os.Build
import android.os.Process
import androidx.core.content.getSystemService
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.reader.loader.ArchivePageLoader
import eu.kanade.tachiyomi.ui.reader.loader.DownloadPageLoader
import eu.kanade.tachiyomi.ui.reader.model.ReaderChapter
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.translation.TranslationManager
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.model.PageTranslation
import eu.kanade.translation.model.TranslationBlock
import eu.kanade.translation.model.movedBy
import eu.kanade.translation.model.normalizeTranslationText
import eu.kanade.translation.presentation.TranslatedPageRenderer
import eu.kanade.translation.recognizer.OcrEngineType
import eu.kanade.translation.recognizer.TextRecognizerLanguage
import eu.kanade.translation.recognizer.online.PcServerConnection
import eu.kanade.translation.recognizer.online.PcServerOcrEngine
import eu.kanade.translation.translator.TextTranslatorLanguage
import eu.kanade.tachiyomi.source.model.Page
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import logcat.LogPriority
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.manga.model.Manga
import tachiyomi.domain.source.service.SourceManager
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ported from Cronos (Copyright (C) 2026 Thierry, AGPL-3.0-only) and hardened for Project Nox:
 * - No CloudPacks / Vercel / Supabase uploads.
 * - Adaptive prefetch window tuned by device RAM class.
 * - Cooperative cancellation on chapter change, large page jump, or reader close.
 */
class LiveReaderTranslator(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onPageTranslated: (ReaderPage) -> Unit,
    private val background: Boolean = false,
) {
    private val translationManager by lazy { Injekt.get<TranslationManager>() }
    private val preferences by lazy { Injekt.get<TranslationPreferences>() }
    private val sourceManager by lazy { Injekt.get<SourceManager>() }
    private val downloadManager by lazy { Injekt.get<DownloadManager>() }

    private val _waitingPage = MutableStateFlow<Int?>(null)
    val waitingPage: StateFlow<Int?> = _waitingPage.asStateFlow()

    private val _progress = MutableStateFlow<LiveProgress?>(null)
    val progress: StateFlow<LiveProgress?> = _progress.asStateFlow()

    private val _isActive = MutableStateFlow(false)
    val isActive: StateFlow<Boolean> = _isActive.asStateFlow()

    private var session: Session? = null
    private val paused = AtomicBoolean(false)
    private val isScrolling = MutableStateFlow(false)

    fun notifyScrollState(scrolling: Boolean) {
        if (isScrolling.value != scrolling) {
            isScrolling.value = scrolling
        }
    }

    fun attach(
        readerChapter: ReaderChapter,
        manga: Manga,
        forced: Boolean = false,
        whole: Boolean = false,
    ) {
        val currentSession = session
        if (currentSession != null && currentSession.chapterId == (readerChapter.chapter.id ?: -1L)) {
            if (!forced || currentSession.isRunning) return
        }
        stop()

        val pages = readerChapter.pages ?: return
        if (pages.isEmpty()) return

        // Downloaded or local archive chapters already carry disk translations or pre-rendered pages.
        val loader = readerChapter.pageLoader
        if (loader is DownloadPageLoader || loader is ArchivePageLoader) {
            if (forced) liveTranslateCallsForDownloadedChapters.incrementAndGet()
            return
        }
        if (!forced && !preferences.liveTranslateOnline().get()) return

        val chapterId = readerChapter.chapter.id ?: return
        val downloaded = runCatching {
            downloadManager.isChapterDownloaded(
                chapterName = readerChapter.chapter.name,
                chapterScanlator = readerChapter.chapter.scanlator,
                chapterUrl = readerChapter.chapter.url,
                mangaTitle = manga.title,
                sourceId = manga.source,
                skipCache = true,
            )
        }.getOrDefault(false)
        if (downloaded && !forced) return
        if (downloaded && forced) liveTranslateCallsForDownloadedChapters.incrementAndGet()

        val sourceLang = TextRecognizerLanguage.fromPref(
            preferences.translateFromLanguage(),
            sourceLangCode = sourceManager.get(manga.source)?.lang,
        )
        val targetLang = TextTranslatorLanguage.fromPref(preferences.translateToLanguage())
        val rawFromPref = preferences.translateFromLanguage().get().trim()
        val hasExplicitDifferentFrom = rawFromPref.isNotEmpty() &&
            !rawFromPref.equals(TextRecognizerLanguage.AUTO_PREF_VALUE, ignoreCase = true) &&
            !sourceLang.code.equals(targetLang.code, ignoreCase = true)
        if (!hasExplicitDifferentFrom && sourceLang.code.equals(targetLang.code, ignoreCase = true)) return
        // Async pre-warm configured OCR engine while page 0 downloads over HTTP.
        scope.launch(Dispatchers.IO) {
            runCatching {
                val ocrType = OcrEngineType.fromPref(preferences.ocrEngine())
                translationManager.prewarmOcrEngine(ocrType, sourceLang)
            }
        }
        val (aheadWindow, behindWindow) = detectPrefetchWindow(context)
        val wholeChapter = whole || (!background && preferences.liveTranslateWholeChapter().get())

        val newSession = Session(
            readerChapter = readerChapter,
            manga = manga,
            chapterId = chapterId,
            pages = pages,
            fromLang = sourceLang,
            toLang = targetLang,
            aheadWindow = aheadWindow,
            behindWindow = behindWindow,
            wholeChapter = wholeChapter,
        )
        session = newSession
        newSession.start()
    }

    fun onPageSelected(page: ReaderPage) {
        val current = session ?: return
        if (current.chapterId != (page.chapter.chapter.id ?: -1L)) return
        current.onFocusChanged(page.index)
    }

    fun skipWaiting() {
        session?.skipWaiting()
        _waitingPage.value = null
    }

    fun pause() {
        paused.set(true)
    }

    fun resume() {
        if (paused.getAndSet(false)) {
            session?.wake()
        }
    }

    fun stop() {
        session?.cancel()
        session = null
        _waitingPage.value = null
        _isActive.value = false
    }

    fun toggle(readerChapter: ReaderChapter, manga: Manga): Boolean {
        return if (_isActive.value) {
            stop()
            false
        } else {
            attach(readerChapter, manga, forced = true)
            true
        }
    }

    private inner class Session(
        private val readerChapter: ReaderChapter,
        private val manga: Manga,
        val chapterId: Long,
        private val pages: List<ReaderPage>,
        private val fromLang: TextRecognizerLanguage,
        private val toLang: TextTranslatorLanguage,
        private val aheadWindow: Int,
        private val behindWindow: Int,
        private var wholeChapter: Boolean,
    ) {
        private val focus = MutableStateFlow(readerChapter.requestedPage.coerceIn(0, pages.lastIndex))
        private val lock = Any()
        private val fileLock = Any()
        private val claimed = HashSet<Int>()
        private val failed = HashSet<Int>()
        private val transientTimedOut = HashSet<Int>()
        private val results = ConcurrentHashMap<Int, PageTranslation>()
        private val own = ConcurrentHashMap<Int, PageTranslation>()
        private val incoming = ConcurrentHashMap<Int, List<Spill>>()
        private val sentBefore = HashMap<Int, MutableSet<Int>>()
        private val activePageJobs = ConcurrentHashMap<Int, Job>()
        private val focusWake = Channel<Unit>(Channel.CONFLATED)
        private var job: Job? = null
        private var saveJob: Job? = null
        private var waitSkipped = false

        private val effectiveAhead: Int
            get() = if (wholeChapter) aheadWindow else minOf(aheadWindow, INTERACTIVE_PREFETCH_AHEAD)

        private val effectiveBehind: Int
            get() = if (wholeChapter) behindWindow else minOf(behindWindow, INTERACTIVE_PREFETCH_BEHIND)

        val isRunning: Boolean
            get() = job?.isActive == true

        fun start() {
            val cacheFile = LiveTranslationCache.file(context, chapterId, fromLang, toLang)
            val initialFocus = focus.value
            if (!background && !waitSkipped && !results.containsKey(initialFocus)) {
                _waitingPage.value = initialFocus + 1
            }
            _isActive.value = true
            for (page in pages) {
                page.translationEditor = LiveTranslationEditorHelper.createEditor(
                    scope = scope,
                    preferences = preferences,
                    mangaTitle = manga.title,
                    chapterName = readerChapter.chapter.name,
                    fromLang = fromLang,
                    toLang = toLang,
                    page = page,
                ) { updated ->
                    updated.pipelineVersion = LiveTranslationCache.CURRENT_PIPELINE_VERSION
                    if (updated.imageSha256.isNullOrBlank()) {
                        updated.imageSha256 = page.stream?.let { s -> LiveTranslationCache.computeSha256Hex(s) }
                    }
                    results[page.index] = updated
                    own[page.index] = updated
                    save(cacheFile)
                    show(page, updated, overwriteRendered = true)
                }
            }

            job = scope.launch(Dispatchers.IO) {
                try {
                    val wholeMarker = LiveTranslationCache.wholeChapterFile(cacheFile)
                    val takenOver = !background && WholeChapterTranslations.takeOver(chapterId)
                    if (takenOver || wholeMarker.exists()) {
                        wholeChapter = true
                        wholeMarker.delete()
                    }

                    // Hydrate previously cached live pages off Main Thread so opening/scrolling never stalls UI.
                    val cachedMap = LiveTranslationCache.read(cacheFile)
                    cachedMap?.forEach { (k, cached) ->
                        val idx = k.toIntOrNull() ?: return@forEach
                        if (idx in pages.indices) {
                            results[idx] = cached
                            own[idx] = cached
                            pages[idx].translation = cached
                        }
                    }
                    // Pre-record native Picture overlay for the focused page immediately off-UI,
                    // then lazily warm remaining cached pages in the background.
                    val renderOpts = buildRenderOptions()
                    pages.getOrNull(initialFocus)?.let { focusPage ->
                        val focusTr = focusPage.translation
                        if (focusTr != null && focusTr.blocks.isNotEmpty() && focusPage.preparedLiveOverlay == null) {
                            focusPage.preparedLiveOverlay = withContext(liveTranslateBgDispatcher) {
                                TranslatedPageRenderer.prepareLiveOverlay(
                                    context = context,
                                    page = focusTr,
                                    openSourceStream = focusPage.stream,
                                    options = renderOpts,
                                )
                            }
                        }
                    }
                    if (!cachedMap.isNullOrEmpty()) {
                        launch(liveTranslateBgDispatcher) {
                            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                            val orderedIndices = computeClaimOrder(
                                focusIndex = initialFocus,
                                pageCount = pages.size,
                                ahead = pages.size,
                                behind = pages.size,
                                wholeChapter = true,
                                alreadySettled = emptySet(),
                            )
                            for (idx in orderedIndices) {
                                if (!currentCoroutineContext().isActive) break
                                val p = pages.getOrNull(idx) ?: continue
                                val tr = p.translation ?: continue
                                if (p.preparedLiveOverlay == null && tr.blocks.isNotEmpty()) {
                                    val prepared = TranslatedPageRenderer.prepareLiveOverlay(
                                        context = context,
                                        page = tr,
                                        openSourceStream = p.stream,
                                        options = renderOpts,
                                    )
                                    if (prepared != null && p.translation === tr) {
                                        p.preparedLiveOverlay = prepared
                                    }
                                }
                            }
                        }
                    }
                    if (results.containsKey(initialFocus)) {
                        _waitingPage.value = null
                    }
                    runSession(cacheFile, initialFocus)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    logcat(LogPriority.WARN, e) { "Live translation session crashed for chapter=$chapterId" }
                } finally {
                    _waitingPage.value = null
                    _isActive.value = false
                    cleanupTempPageFiles(chapterId)
                    val doneCount = results.size
                    val failCount = failed.size
                    _progress.value = LiveProgress(
                        done = doneCount,
                        failed = failCount,
                        total = pages.size,
                        finished = true,
                    )
                }
            }
        }

        fun onFocusChanged(newIndex: Int) {
            val prev = focus.value
            val clamped = newIndex.coerceIn(0, pages.lastIndex)
            focus.value = clamped
            var clearedRetryable = false
            synchronized(lock) {
                val minIdx = (clamped - effectiveBehind).coerceAtLeast(0)
                val maxIdx = (clamped + effectiveAhead).coerceAtMost(pages.lastIndex)
                val toRetry = transientTimedOut.filter { it in minIdx..maxIdx }
                if (toRetry.isNotEmpty()) {
                    failed.removeAll(toRetry.toSet())
                    transientTimedOut.removeAll(toRetry.toSet())
                    clearedRetryable = true
                }
            }
            if (!wholeChapter) {
                val minKeep = (clamped - effectiveBehind).coerceAtLeast(0)
                val maxKeep = (clamped + effectiveAhead).coerceAtMost(pages.lastIndex)
                activePageJobs.entries.toList().forEach { (idx, pageJob) ->
                    if (idx !in minKeep..maxKeep) {
                        pageJob.cancel()
                    }
                }
                // Preempt furthest non-focus worker immediately if all slots are busy on jump.
                if (activePageJobs.size >= 2 && !activePageJobs.containsKey(clamped)) {
                    activePageJobs.entries
                        .filter { it.key != clamped }
                        .maxByOrNull { kotlin.math.abs(it.key - clamped) }
                        ?.value
                        ?.cancel()
                }
            }
            if (clearedRetryable || clamped != prev) {
                focusWake.trySend(Unit)
                wake()
            }
            if (!background && !waitSkipped) {
                if (results.containsKey(clamped)) {
                    logcat(LogPriority.INFO) {
                        "LivePrefetchHit page=$clamped displayLatencyMs=0 blocks=${results[clamped]?.blocks?.size ?: 0}"
                    }
                    _waitingPage.value = null
                } else {
                    _waitingPage.value = clamped + 1
                }
            } else if (kotlin.math.abs(newIndex - prev) > aheadWindow + 2) {
                _waitingPage.value = null
            }
        }

        fun skipWaiting() {
            waitSkipped = true
            _waitingPage.value = null
        }

        fun wake() {
            if (job?.isActive != true && !allSettled()) {
                start()
            }
        }

        fun cancel() {
            job?.cancel()
            job = null
        }

        private suspend fun runSession(cacheFile: File, initialFocus: Int) = coroutineScope {
            val ocrType = OcrEngineType.fromPref(preferences.ocrEngine())
            val configuredPcUrl = preferences.ocrPcServerUrl().get().trim()
            val strictOffline = preferences.translationStrictOfflineMode().get()
            val pcServer: PcServerOcrEngine? = if (
                ocrType == OcrEngineType.PC_SERVER &&
                !strictOffline &&
                configuredPcUrl.isNotEmpty()
            ) {
                PcServerOcrEngine(context, fromLang, preferences)
            } else {
                null
            }
            if (pcServer != null) {
                PcServerConnection.readingDirection = when (preferences.ocrReadingOrderMode().get()) {
                    1 -> "rtl"
                    2 -> "ltr"
                    else -> null
                }
            }

            // Emit cached pages already attached before starting new workers.
            for (idx in results.keys) {
                show(pages[idx], results[idx]!!)
            }

            if (!background && !waitSkipped && _waitingPage.value != null) {
                launch {
                    delay(FIRST_PAGE_HEAD_START_MS)
                    if (_waitingPage.value != null) {
                        _waitingPage.value = null
                    }
                }
            }

            val workerCount = if (pcServer != null) PC_SERVER_WORKERS else 2
            val refineLimiter = Semaphore(LiveRefinement.MAX_CONCURRENT)
            val refineJobs = ArrayList<Job>()

            val pipelineSignature = LiveTranslationCache.computePipelineSignature(context, preferences)
            val workers = List(workerCount) {
                launch(liveTranslateBgDispatcher) {
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                    while (!allSettled()) {
                        if (paused.get()) {
                            delay(IDLE_RETRY_MS)
                            continue
                        }
                        if (isScrolling.value) {
                            runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST) }
                            withTimeoutOrNull(FOCUS_SCROLL_YIELD_MS) { isScrolling.first { !it } }
                        }
                        val page = claimNext()
                        if (page == null) {
                            // Clear wait indicator if current focus already resolved or window empty.
                            if (_waitingPage.value != null &&
                                (results.containsKey(focus.value) || focus.value in failed)
                            ) {
                                _waitingPage.value = null
                            }
                            withTimeoutOrNull(IDLE_RETRY_MS) { focusWake.receive() }
                            continue
                        }
                        var isFailure = false
                        var isTransientTimeout = false
                        var wasCancelledByFocusJump = false
                        var keepRefineFile: File? = null
                        val inFlight = LiveTranslationInFlightRegistry.register(chapterId, page.index, fromLang, toLang)
                        var settledResult: PageTranslation? = null
                        val pageJob = coroutineScope {
                            val jobHandle = launch {
                                try {
                                    // Pause prefetch work cleanly while active scrolling/fling is happening
                                    // and demote background worker thread priority so UI/RenderThread wins CPU.
                                    if (isScrolling.value) {
                                        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_LOWEST) }
                                        val waitMs = if (page.index != focus.value) SCROLL_YIELD_MS else FOCUS_SCROLL_YIELD_MS
                                        withTimeoutOrNull(waitMs) { isScrolling.first { !it } }
                                    } else {
                                        runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                                    }
                                    if (!ensurePageStreamReady(page)) {
                                        isFailure = true
                                        isTransientTimeout = page.status !is Page.State.Error
                                        return@launch
                                    }
                                    val translated = translate(page, fromLang, toLang, pcServer)
                            keepRefineFile = translated.keptFile
                            val basePage = translated.result.page
                            if (basePage != null) {
                                val pageSha = page.stream?.let { s -> LiveTranslationCache.computeSha256Hex(s) }
                                basePage.imageSha256 = pageSha
                                basePage.pipelineVersion = LiveTranslationCache.CURRENT_PIPELINE_VERSION
                                basePage.pipelineSignature = pipelineSignature
                                basePage.mangaId = manga.id
                                basePage.pageIndex = page.index
                                settledResult = basePage
                                own[page.index] = basePage
                                val stitched = translated.stitch
                                val spills = if (stitched != null) spillsOf(page.index, basePage, stitched) else emptyMap()
                                val updatedIndices = HashSet<Int>()
                                spills.forEach { (neighbourIdx, spill) ->
                                    if (neighbourIdx in pages.indices) {
                                        val sent = synchronized(lock) {
                                            sentBefore.getOrPut(page.index) { HashSet() }.add(neighbourIdx)
                                            incoming.merge(neighbourIdx, listOf(spill)) { a, b -> a + b }
                                        }
                                        if (sent != null) {
                                            val neighbourBase = own[neighbourIdx] ?: results[neighbourIdx]
                                            if (neighbourBase != null) {
                                                val merged = incoming[neighbourIdx].orEmpty()
                                                    .fold(neighbourBase) { acc, sp -> withSpill(acc, sp) }
                                                results[neighbourIdx] = merged
                                                updatedIndices += neighbourIdx
                                            }
                                        }
                                    }
                                }

                                val mergedOwn = incoming[page.index].orEmpty()
                                    .fold(basePage) { acc, sp -> withSpill(acc, sp) }
                                results[page.index] = mergedOwn
                                updatedIndices += page.index

                                for (idx in updatedIndices) {
                                    results[idx]?.let { show(pages[idx], it, overwriteRendered = true) }
                                }
                                scheduleSave(cacheFile)

                                val refineId = translated.result.refineId
                                val kept = keepRefineFile
                                if (refineId != null && pcServer != null && kept != null && kept.exists()) {
                                    refineJobs += launch {
                                        refineLimiter.withPermit {
                                            try {
                                                refine(page, refineId, translated, kept, fromLang, toLang, pcServer, cacheFile)
                                            } finally {
                                                kept.delete()
                                            }
                                        }
                                    }
                                    keepRefineFile = null
                                }
                            } else {
                                // Textless or watermark-only page: mark settled and publish empty translation so readers never stall.
                                val emptyPage = PageTranslation()
                                results[page.index] = emptyPage
                                show(page, emptyPage)
                            }
                            if (_waitingPage.value == page.index + 1 || results.containsKey(focus.value)) {
                                _waitingPage.value = null
                            }
                        } catch (e: CancellationException) {
                            keepRefineFile?.delete()
                            throw e
                        } catch (e: Throwable) {
                            keepRefineFile?.delete()
                            isFailure = true
                            isTransientTimeout = true
                            logcat(LogPriority.WARN, e) { "Live translation failed for page ${page.index}" }
                        }
                            }
                            activePageJobs[page.index] = jobHandle
                            try {
                                jobHandle.join()
                                wasCancelledByFocusJump = jobHandle.isCancelled
                            } finally {
                                activePageJobs.remove(page.index, jobHandle)
                                LiveTranslationInFlightRegistry.complete(
                                    chapterId = chapterId,
                                    pageIndex = page.index,
                                    from = fromLang,
                                    to = toLang,
                                    deferred = inFlight,
                                    result = settledResult,
                                )
                            }
                        }
                        if (!currentCoroutineContext().isActive) {
                            release(page.index, failed = false, transientTimeout = false)
                            throw CancellationException("Live translation worker cancelled")
                        }
                        if (wasCancelledByFocusJump) {
                            release(page.index, failed = false, transientTimeout = false)
                        } else {
                            release(page.index, isFailure, isTransientTimeout)
                        }
                        _progress.value = LiveProgress(
                            done = results.size,
                            failed = failed.size,
                            total = pages.size,
                            finished = false,
                        )
                    }
                }
            }

            workers.forEach { it.join() }
            refineJobs.forEach { it.join() }
            saveJob?.cancel()
            save(cacheFile)
        }

        private suspend fun refine(
            page: ReaderPage,
            refineId: String,
            firstPass: Translated,
            imageFile: File,
            fromLang: TextRecognizerLanguage,
            toLang: TextTranslatorLanguage,
            pcServer: PcServerOcrEngine,
            cacheFile: File,
        ) {
            try {
                var refinedOcr: eu.kanade.translation.recognizer.OcrPage? = null
                for (waitMs in LiveRefinement.POLL_DELAYS_MS) {
                    delay(waitMs)
                    if (!stillWanted(page.index) || paused.get()) return
                    refinedOcr = pcServer.refine(refineId, firstPass.result.textCorrections)
                    if (refinedOcr != null) break
                }
                if (refinedOcr == null || !stillWanted(page.index)) return

                val stitch = firstPass.stitch
                val secondPass = translationManager.translateLivePage(
                    imageFile = imageFile,
                    fromLang = fromLang,
                    toLang = toLang,
                    mangaTitle = manga.title,
                    chapterName = readerChapter.chapter.name,
                    pcServerEngine = pcServer,
                    ownTop = stitch?.top ?: 0,
                    ownHeight = stitch?.height,
                    previousLines = previousLines(page.index),
                    ocrOverride = refinedOcr,
                    reuse = firstPass.result.translations,
                )
                val baseNew = secondPass.page ?: return
                val previousShown = results[page.index]
                baseNew.pipelineVersion = LiveTranslationCache.CURRENT_PIPELINE_VERSION
                baseNew.imageSha256 = previousShown?.imageSha256
                    ?: page.stream?.let { s -> LiveTranslationCache.computeSha256Hex(s) }
                val incomingForOwn = incoming[page.index].orEmpty()
                val mergedOwn = incomingForOwn.fold(baseNew) { acc, sp -> withSpill(acc, sp) }
                if (!LiveRefinement.meaningfullyChanged(previousShown, mergedOwn)) return

                own[page.index] = baseNew
                results[page.index] = mergedOwn
                val updated = ArrayList<Pair<Int, PageTranslation>>()
                updated += page.index to mergedOwn

                val newSpills = if (stitch != null) spillsOf(page.index, baseNew, stitch) else emptyMap()
                newSpills.forEach { (neighbourIdx, spill) ->
                    if (neighbourIdx in pages.indices) {
                        val list = incoming.compute(neighbourIdx) { _, existing -> (existing.orEmpty()) + spill }.orEmpty()
                        val neighbourBase = own[neighbourIdx] ?: results[neighbourIdx]
                        if (neighbourBase != null) {
                            val rebuilt = list.fold(neighbourBase) { acc, sp -> withSpill(acc, sp) }
                            results[neighbourIdx] = rebuilt
                            updated += neighbourIdx to rebuilt
                        }
                    }
                }
                for ((idx, tr) in updated) show(pages[idx], tr, overwriteRendered = true)
                scheduleSave(cacheFile)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Throwable) {
                logcat(LogPriority.WARN, e) { "Live refinement failed for page ${page.index}" }
            }
        }

        private fun stillWanted(index: Int): Boolean {
            if (wholeChapter) return true
            val at = focus.value
            return index in (at - REFINE_KEEP_BEHIND)..(at + aheadWindow)
        }

        private suspend fun translate(
            page: ReaderPage,
            fromLang: TextRecognizerLanguage,
            toLang: TextTranslatorLanguage,
            pcServer: PcServerOcrEngine?,
        ): Translated {
            val stream = page.stream ?: return Translated(LivePageResult(null), null, null)
            val timingTotalStart = android.os.SystemClock.elapsedRealtime()
            val decodeStart = android.os.SystemClock.elapsedRealtime()
            val file = File(context.cacheDir, "$PAGES_DIR/$chapterId-${page.index}.img")
            file.parentFile?.mkdirs()
            var keep: File? = null
            try {
                val isFocusedPage = page.index == focus.value
                val previous = if (isFocusedPage) null else pages.getOrNull(page.index - 1)?.takeIf { it.status == Page.State.Ready }
                val next = if (isFocusedPage) null else pages.getOrNull(page.index + 1)?.takeIf { it.status == Page.State.Ready }
                val stitch = if (previous != null || next != null) {
                    runCatching { LivePageStitcher.write(page, previous, next, file) }.getOrElse {
                        stream().use { input -> file.outputStream().use { input.copyTo(it) } }
                        null
                    }
                } else {
                    stream().use { input -> file.outputStream().use { input.copyTo(it) } }
                    null
                }
                val decodeMs = android.os.SystemClock.elapsedRealtime() - decodeStart
                // Viewport-first Webtoon tile streaming: for tall vertical strips (>= 3600px or aspect >= 3.2x),
                // detect/translate/emit the top visible band (~2200px) first so balloons appear rapidly while
                // the full strip finishes seamlessly right after.
                var partialTileEmitted = false
                if (isFocusedPage && pcServer == null && stitch == null && file.isFile) {
                    val bOpts = android.graphics.BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    android.graphics.BitmapFactory.decodeFile(file.absolutePath, bOpts)
                    val fullW = bOpts.outWidth
                    val fullH = bOpts.outHeight
                    if (fullW > 0 && (fullH >= WEBTOON_TILE_MIN_HEIGHT || fullH.toFloat() / fullW >= WEBTOON_TILE_MIN_ASPECT)) {
                        val tileH = minOf(WEBTOON_FIRST_TILE_HEIGHT, fullH)
                        val tileFile = File(file.parentFile, "$chapterId-${page.index}-tile0.jpg")
                        val wroteTile = runCatching {
                            val dec = if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.S) {
                                android.graphics.BitmapRegionDecoder.newInstance(file.absolutePath)
                            } else {
                                @Suppress("DEPRECATION")
                                android.graphics.BitmapRegionDecoder.newInstance(file.absolutePath, false)
                            }
                            try {
                                val bmp = dec.decodeRegion(android.graphics.Rect(0, 0, fullW, tileH), null)
                                if (bmp != null) {
                                    tileFile.outputStream().use { out ->
                                        bmp.compress(Bitmap.CompressFormat.JPEG, 90, out)
                                    }
                                    bmp.recycle()
                                    true
                                } else {
                                    false
                                }
                            } finally {
                                dec.recycle()
                            }
                        }.getOrDefault(false)
                        if (wroteTile && tileFile.isFile && tileFile.length() > 0L) {
                            try {
                                val tileStart = android.os.SystemClock.elapsedRealtime()
                                val tileRes = runCatching {
                                    translationManager.translateLivePage(
                                        imageFile = tileFile,
                                        fromLang = fromLang,
                                        toLang = toLang,
                                        mangaTitle = manga.title,
                                        chapterName = readerChapter.chapter.name,
                                        pcServerEngine = null,
                                        fastLive = true,
                                    )
                                }.getOrNull()
                                val tilePage = tileRes?.page
                                if (tilePage != null && tilePage.blocks.isNotEmpty()) {
                                    val partialPage = tilePage.copy(
                                        imgWidth = fullW.toFloat(),
                                        imgHeight = fullH.toFloat(),
                                        pageIndex = page.index,
                                        mangaId = manga.id,
                                        imageSha256 = page.stream?.let { s -> LiveTranslationCache.computeSha256Hex(s) },
                                        pipelineVersion = LiveTranslationCache.CURRENT_PIPELINE_VERSION,
                                        pipelineSignature = LiveTranslationCache.computePipelineSignature(context, preferences),
                                    )
                                    logcat(LogPriority.INFO) {
                                        "LiveWebtoonTileFirst page=${page.index} tileH=$tileH/$fullH " +
                                            "tileMs=${android.os.SystemClock.elapsedRealtime() - tileStart} blocks=${partialPage.blocks.size}"
                                    }
                                    results[page.index] = partialPage
                                    scheduleSave(LiveTranslationCache.file(context, chapterId, fromLang, toLang))
                                    show(page, partialPage)
                                    partialTileEmitted = true
                                }
                            } finally {
                                tileFile.delete()
                            }
                        }
                    }
                }
                if (isScrolling.value && (!isFocusedPage || partialTileEmitted)) {
                    withTimeoutOrNull(SCROLL_YIELD_MS) { isScrolling.first { !it } }
                }
                val translation = translationManager.translateLivePage(
                    imageFile = file,
                    fromLang = fromLang,
                    toLang = toLang,
                    mangaTitle = manga.title,
                    chapterName = readerChapter.chapter.name,
                    pcServerEngine = pcServer,
                    ownTop = stitch?.top ?: 0,
                    ownHeight = stitch?.height,
                    previousLines = previousLines(page.index),
                    fastLive = true,
                )
                val totalMs = android.os.SystemClock.elapsedRealtime() - timingTotalStart
                val tb = translation.timing
                logcat(LogPriority.INFO) {
                    "LiveReaderTiming page=${page.index} focused=$isFocusedPage decodeMs=$decodeMs " +
                        "totalMs=$totalMs ocrEngine=${tb?.ocrEngineTag.orEmpty()} initMs=${tb?.modelInitMs ?: 0} " +
                        "detMs=${tb?.detectMs ?: 0} recMs=${tb?.recognizeMs ?: 0} analyzeMs=${tb?.analyzeMs ?: 0} " +
                        "translateMs=${tb?.translateMs ?: 0} inpaintMs=${tb?.inpaintMs ?: 0} " +
                        "heapMb=${tb?.nativeHeapMb ?: 0f} blocks=${translation.page?.blocks?.size ?: 0}"
                }
                if (translation.refineId != null && pcServer != null) {
                    val refineFile = File(file.parentFile, "$chapterId-${page.index}-refine.img")
                    refineFile.delete()
                    if (file.renameTo(refineFile)) keep = refineFile
                }
                return Translated(translation, stitch, keep)
            } finally {
                if (keep == null) file.delete()
            }
        }

        private fun spillsOf(
            index: Int,
            page: PageTranslation,
            stitch: LivePageStitcher.Stitch,
        ): Map<Int, Spill> {
            val height = stitch.height.toFloat()
            val drawn = page.blocks.filter { !it.eraseOnly && !it.captionOnly && it.translation.isNotBlank() }
            val up = drawn.filter { it.y < 0f && it.y + it.height > 0f }
            val down = drawn.filter { it.y < height && it.y + it.height > height }
            return buildMap {
                if (up.isNotEmpty() && stitch.previousHeight != null) {
                    val h = stitch.previousHeight.toFloat()
                    put(index - 1, Spill(up.map { it.movedBy(h) }, stitch.width.toFloat(), h))
                }
                if (down.isNotEmpty() && stitch.nextHeight != null) {
                    put(index + 1, Spill(down.map { it.movedBy(-height) }, stitch.width.toFloat(), stitch.nextHeight.toFloat()))
                }
            }
        }

        private fun previousLines(index: Int): List<Pair<String, String>> {
            val lines = ArrayList<Pair<String, String>>()
            for (i in maxOf(0, index - CONTEXT_PAGES) until index) {
                val done = results[i] ?: continue
                done.blocks
                    .filter { !it.eraseOnly && it.translation.isNotBlank() && it.text.any(Char::isLetter) }
                    .sortedWith(compareBy({ it.y }, { it.x }))
                    .forEach { lines += oneLine(it.text) to oneLine(it.translation) }
            }
            return lines.takeLast(CONTEXT_LINES)
        }

        private fun oneLine(text: String): String = text.split('\n', '\r').joinToString(" ").trim().take(140)

        private suspend fun awaitNeighbour(page: ReaderPage): ReaderPage? {
            when (page.status) {
                Page.State.Ready -> return page
                is Page.State.Error, Page.State.Queue -> return null
                else -> Unit
            }
            val state = withTimeoutOrNull(NEIGHBOUR_WAIT_MS) {
                page.statusFlow.first { it == Page.State.Ready || it is Page.State.Error }
            }
            return page.takeIf { state == Page.State.Ready }
        }

        private suspend fun ensurePageStreamReady(page: ReaderPage): Boolean {
            // Never compete with the currently focused RAW image load during prefetch!
            val currentFocus = focus.value
            if (page.index != currentFocus && currentFocus in pages.indices &&
                pages[currentFocus].status != Page.State.Ready &&
                pages[currentFocus].status !is Page.State.Error
            ) {
                withTimeoutOrNull(FOCUS_LOAD_YIELD_MS) {
                    pages[currentFocus].statusFlow.first {
                        it == Page.State.Ready || it is Page.State.Error
                    }
                }
            }
            repeat(MAX_IMAGE_LOAD_ATTEMPTS) { attempt ->
                when (page.status) {
                    is Page.State.Error -> readerChapter.pageLoader?.retryPage(page)
                    is Page.State.Queue -> readerChapter.pageLoader?.loadQuietly(page)
                    else -> Unit
                }
                if (page.status !is Page.State.Ready && page.status !is Page.State.Error) {
                    withTimeoutOrNull(WAIT_FOR_IMAGE_MS) {
                        page.statusFlow.first { it is Page.State.Ready || it is Page.State.Error }
                    }
                }
                if (page.status is Page.State.Ready) {
                    val streamFn = page.stream
                    val readable = streamFn != null && runCatching {
                        streamFn().use { input -> input.read() >= 0 }
                    }.getOrDefault(false)
                    if (readable) return true
                    page.status = Page.State.Error(IllegalStateException("Cached page stream unavailable"))
                    readerChapter.pageLoader?.retryPage(page)
                }
                if (attempt < MAX_IMAGE_LOAD_ATTEMPTS - 1) {
                    delay(IMAGE_RETRY_BACKOFF_MS * (attempt + 1))
                }
            }
            return page.status is Page.State.Ready && page.stream != null
        }

        private fun claimNext(): ReaderPage? = synchronized(lock) {
            if (pages.isEmpty()) return null
            val order = computeClaimOrder(
                focusIndex = focus.value,
                pageCount = pages.size,
                ahead = effectiveAhead,
                behind = effectiveBehind,
                wholeChapter = wholeChapter,
                alreadySettled = results.keys + failed + claimed,
            )
            if (order.isEmpty()) return null
            val focusIdx = focus.value
            val pick = if (focusIdx in order) {
                focusIdx
            } else {
                order.firstOrNull { pages[it].status == Page.State.Ready } ?: order.first()
            }
            claimed.add(pick)
            pages[pick]
        }

        private fun allSettled(): Boolean = synchronized(lock) {
            pages.indices.all { it in failed || results.containsKey(it) }
        }

        private fun release(index: Int, failed: Boolean, transientTimeout: Boolean = false) {
            synchronized(lock) {
                claimed.remove(index)
                if (failed) {
                    this.failed.add(index)
                    if (transientTimeout) this.transientTimedOut.add(index)
                }
            }
        }

        private fun buildRenderOptions(): TranslatedPageRenderer.RenderOptions =
            TranslatedPageRenderer.RenderOptions(
                font = TranslationFont.fromPreferenceValue(preferences.translationFont().get()),
                fontPerBalloonType = runCatching { preferences.fontPerBalloonType().get() }.getOrDefault(true),
                contourFitting = runCatching { preferences.balloonContourFitting().get() }.getOrDefault(true),
                blendLettering = runCatching { preferences.blendLetteringIntoArt().get() }.getOrDefault(false),
            )

        private suspend fun show(
            page: ReaderPage,
            translation: PageTranslation,
            overwriteRendered: Boolean = false,
        ) {
            if (page.renderedTranslationReady || page.translatedStream != null) {
                page.translatedStream = null
                page.renderedTranslationReady = false
                page.renderedVersion++
            }
            if (isScrolling.value) {
                withTimeoutOrNull(UI_SWAP_DEFER_MS) { isScrolling.first { !it } }
            }
            val preparedOverlay = if (translation.blocks.isNotEmpty()) {
                val options = buildRenderOptions()
                withContext(liveTranslateBgDispatcher) {
                    runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                    TranslatedPageRenderer.prepareLiveOverlay(
                        context = context,
                        page = translation,
                        openSourceStream = page.stream,
                        options = options,
                    )
                }
            } else {
                null
            }
            // Instant overlay-first display on Main (zero synchronous WebP rasterization stall);
            // yield briefly while user is actively flinging so overlay swaps never hitch RenderThread.
            if (isScrolling.value) {
                withTimeoutOrNull(UI_SWAP_DEFER_MS) { isScrolling.first { !it } }
            }
            withContext(Dispatchers.Main) {
                if (page.index == focus.value || _waitingPage.value == page.index + 1) {
                    _waitingPage.value = null
                }
                page.preparedLiveOverlay = preparedOverlay
                page.translation = translation
                onPageTranslated(page)
            }
        }

        private suspend fun rasterizeLivePage(
            page: ReaderPage,
            translation: PageTranslation,
            overwrite: Boolean,
        ): File? {
            val streamFn = page.stream ?: return null
            val target = LiveTranslationCache.renderedPageFile(context, chapterId, page.index)
            if (!overwrite && target.isFile && target.length() > 0L) {
                return target
            }
            val options = buildRenderOptions()
            val result = withContext(liveTranslateBgDispatcher) {
                runCatching { Process.setThreadPriority(Process.THREAD_PRIORITY_BACKGROUND) }
                TranslatedPageRenderer.renderPage(
                    context = context,
                    openSourceStream = streamFn,
                    page = translation,
                    options = options,
                )
            } ?: return null
            return try {
                withContext(Dispatchers.IO) {
                    target.parentFile?.mkdirs()
                    val tmp = File(target.parentFile, "${target.name}.tmp")
                    @Suppress("DEPRECATION")
                    val format = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                        Bitmap.CompressFormat.WEBP_LOSSY
                    } else {
                        Bitmap.CompressFormat.WEBP
                    }
                    tmp.outputStream().use { out ->
                        if (!result.bitmap.compress(format, LIVE_WEBP_QUALITY, out)) {
                            tmp.delete()
                            return@withContext null
                        }
                    }
                    if (!tmp.renameTo(target)) {
                        target.delete()
                        if (!tmp.renameTo(target)) {
                            tmp.delete()
                            return@withContext null
                        }
                    }
                    target
                }
            } finally {
                result.bitmap.recycle()
            }
        }

        private fun scheduleSave(cacheFile: File) {
            synchronized(fileLock) {
                saveJob?.cancel()
                saveJob = scope.launch(Dispatchers.IO) {
                    delay(SAVE_DEBOUNCE_MS)
                    save(cacheFile)
                }
            }
        }

        private fun save(cacheFile: File) {
            synchronized(fileLock) {
                val snapshot: Map<String, PageTranslation> = results
                    .filterValues { it.blocks.isNotEmpty() }
                    .mapKeys { it.key.toString() }
                LiveTranslationCache.writeAtomic(cacheFile, snapshot, pages.size)
            }
        }
    }

    private class Translated(
        val result: LivePageResult,
        val stitch: LivePageStitcher.Stitch?,
        val keptFile: File?,
    )

    internal class Spill(
        val blocks: List<TranslationBlock>,
        val width: Float,
        val height: Float,
    )

    internal companion object {
        private val liveTranslateBgDispatcher = Executors.newFixedThreadPool(2) { runnable ->
            Thread(runnable, "NoxLiveTranslateBg").apply {
                isDaemon = true
                priority = Thread.MIN_PRIORITY
            }
        }.asCoroutineDispatcher()
        private const val SCROLL_YIELD_MS = 1_200L
        private const val FOCUS_SCROLL_YIELD_MS = 650L
        private const val FOCUS_LOAD_YIELD_MS = 2_500L
        private const val UI_SWAP_DEFER_MS = 850L
        private const val WEBTOON_TILE_MIN_HEIGHT = 3_600
        private const val WEBTOON_TILE_MIN_ASPECT = 3.2f
        private const val WEBTOON_FIRST_TILE_HEIGHT = 2_200
        val liveTranslateCallsForDownloadedChapters = java.util.concurrent.atomic.AtomicInteger(0)
        private const val INTERACTIVE_PREFETCH_AHEAD = 3
        private const val INTERACTIVE_PREFETCH_BEHIND = 1
        private const val MAX_IMAGE_LOAD_ATTEMPTS = 3
        private const val IMAGE_RETRY_BACKOFF_MS = 220L
        private const val FIRST_PAGE_HEAD_START_MS = 900L
        const val PAGES_DIR = "nox_live_pages"
        const val PC_SERVER_WORKERS = 3
        const val WAIT_FOR_IMAGE_MS = 15_000L
        const val IDLE_RETRY_MS = 100L
        const val PAGES_AHEAD_DEFAULT = 8
        const val PAGES_BEHIND_DEFAULT = 3
        const val PAGES_AHEAD_LOW_RAM = 4
        const val PAGES_BEHIND_LOW_RAM = 2
        const val NEIGHBOUR_WAIT_MS = 20L
        const val SAVE_DEBOUNCE_MS = 1_500L
        private const val LIVE_WEBP_QUALITY = 86
        const val REFINE_KEEP_BEHIND = 5
        const val CONTEXT_PAGES = 3
        const val CONTEXT_LINES = 24

        internal fun detectPrefetchWindow(context: Context): Pair<Int, Int> {
            val am = context.getSystemService<ActivityManager>()
            return computePrefetchWindow(
                isLowRamDevice = am?.isLowRamDevice == true,
                memoryClassMb = am?.memoryClass ?: 512,
            )
        }

        internal fun computePrefetchWindow(isLowRamDevice: Boolean, memoryClassMb: Int): Pair<Int, Int> {
            return if (isLowRamDevice || memoryClassMb <= 256) {
                PAGES_AHEAD_LOW_RAM to PAGES_BEHIND_LOW_RAM
            } else {
                PAGES_AHEAD_DEFAULT to PAGES_BEHIND_DEFAULT
            }
        }

        internal fun computeClaimOrder(
            focusIndex: Int,
            pageCount: Int,
            ahead: Int,
            behind: Int,
            wholeChapter: Boolean,
            alreadySettled: Set<Int> = emptySet(),
        ): List<Int> {
            if (pageCount <= 0) return emptyList()
            val start = focusIndex.coerceIn(0, pageCount - 1)
            val rawOrder = if (wholeChapter) {
                (start until pageCount).toList() + (start - 1 downTo 0).toList()
            } else {
                (start..minOf(pageCount - 1, start + ahead)).toList() +
                    (start - 1 downTo maxOf(0, start - behind)).toList()
            }
            return rawOrder.filterNot { it in alreadySettled }
        }

        internal fun withSpill(target: PageTranslation, spill: Spill): PageTranslation {
            fun overlaps(a: TranslationBlock, b: TranslationBlock): Boolean {
                val w = minOf(a.x + a.width, b.x + b.width) - maxOf(a.x, b.x)
                val h = minOf(a.y + a.height, b.y + b.height) - maxOf(a.y, b.y)
                if (w <= 0f || h <= 0f) return false
                val smaller = minOf(a.width * a.height, b.width * b.height).coerceAtLeast(1f)
                return w * h >= smaller * 0.5f
            }
            val kept = target.blocks.filterNot { old ->
                val oldKey = LiveRefinement.key(old.text)
                spill.blocks.any { new ->
                    val newKey = LiveRefinement.key(new.text)
                    (old.eraseOnly && overlaps(old, new)) ||
                        (old.text == new.text && kotlin.math.abs(old.x - new.x) < 1f && kotlin.math.abs(old.y - new.y) < 1f) ||
                        (!old.eraseOnly && oldKey.isNotEmpty() && newKey.isNotEmpty() &&
                            (oldKey == newKey ||
                                (oldKey.length >= 6 && newKey.contains(oldKey)) ||
                                (newKey.length >= 6 && oldKey.contains(newKey))) &&
                            overlaps(old, new))
                }
            }
            return target.copy(
                blocks = (kept + spill.blocks).toMutableList(),
                imgWidth = target.imgWidth.takeIf { it > 0f } ?: spill.width,
                imgHeight = target.imgHeight.takeIf { it > 0f } ?: spill.height,
            )
        }
    }

    private fun cleanupTempPageFiles(chapterId: Long) {
        runCatching {
            val dir = File(context.cacheDir, PAGES_DIR)
            if (!dir.exists()) return
            val prefix = "$chapterId-"
            dir.listFiles()?.forEach { f ->
                if (f.name.startsWith(prefix)) f.delete()
            }
        }
    }
}

data class LiveProgress(
    val done: Int,
    val failed: Int,
    val total: Int,
    val finished: Boolean = false,
)
