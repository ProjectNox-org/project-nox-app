package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import android.content.res.Resources
import android.view.LayoutInflater
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.widget.FrameLayout
import androidx.compose.ui.text.font.FontFamily
import androidx.core.view.isVisible
import androidx.core.view.updateLayoutParams
import androidx.core.view.updateMargins
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import eu.kanade.tachiyomi.databinding.ReaderErrorBinding
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderProgressIndicator
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.util.system.dpToPx
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.model.ManualTranslationPosition
import eu.kanade.translation.presentation.TranslatedPageRenderer
import eu.kanade.translation.presentation.PreparedOverlayCache
import eu.kanade.translation.presentation.WebtoonTranslationOverlayView
import kotlinx.coroutines.flow.first
import eu.kanade.translation.presentation.WebtoonTranslationsView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.launchIn
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.launch
import kotlinx.coroutines.supervisorScope
import logcat.LogPriority
import okio.Buffer
import okio.BufferedSource
import tachiyomi.core.common.util.lang.launchIO
import tachiyomi.core.common.util.lang.withIOContext
import tachiyomi.core.common.util.lang.withUIContext
import tachiyomi.core.common.util.system.ImageUtil
import tachiyomi.core.common.util.system.logcat
import tachiyomi.domain.translation.TranslationPreferences
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get

/** Holder of the webtoon reader for a single page of a chapter. */
class WebtoonPageHolder(
    private val frame: ReaderPageImageView,
    viewer: WebtoonViewer,
    translationPreferences: TranslationPreferences = Injekt.get(),
    private val font: TranslationFont = TranslationFont.fromPref(translationPreferences.translationFont()),
    private val readerPreferences: ReaderPreferences = Injekt.get(),
) : WebtoonBaseHolder(frame, viewer) {

    private var showTranslations = true
    private val overlayView: WebtoonTranslationOverlayView = WebtoonTranslationOverlayView(context)
    private var translationsView: WebtoonTranslationsView? = null
    private var translationPageIndex: Int? = null
    private var overlayPrepareJob: Job? = null
    private var pendingDeferredOverlay = false
    private var pendingDeferredDecode = false

    private val progressIndicator = createProgressIndicator()
    private lateinit var progressContainer: ViewGroup
    private var errorLayout: ReaderErrorBinding? = null
    private val parentHeight get() = viewer.recycler.height
    private var page: ReaderPage? = null
    private var loadedPageIndex: Int = -1
    private var loadedUsePreRendered: Boolean? = null
    private var loadedRenderedVersion: Int = -1
    private val scope = MainScope()
    private var loadJob: Job? = null
    private var rerenderJob: Job? = null
    private var showTranslationsJob: Job? = null

    init {
        refreshLayoutParams()
        frame.addView(overlayView, MATCH_PARENT, MATCH_PARENT)
        frame.onImageLoaded = { onImageDecoded() }
        frame.onImageLoadError = { error -> setError(error) }
        frame.onScaleChanged = { viewer.activity.hideMenu() }

        showTranslations = readerPreferences.showTranslations.get()
    }

    fun bind(page: ReaderPage) {
        // A WebtoonPageHolder is recycled. Always detach the overlay from the previous
        // page before binding a new one; otherwise an old translation can remain visible
        // while the new image/translation is loading.
        clearTranslationsView()
        this.page = page
        loadedPageIndex = -1
        loadedUsePreRendered = null
        loadedRenderedVersion = -1
        if (showTranslationsJob?.isActive != true) {
            showTranslationsJob = readerPreferences.showTranslations.changes().onEach {
                val changed = showTranslations != it
                showTranslations = it
                val currentPage = this@WebtoonPageHolder.page
                if (changed && currentPage?.translatedStream != null) {
                    clearTranslationsView()
                    setImage(currentPage)
                } else if (it) {
                    overlayView.setRenderOverlay(true)
                    if (overlayView.currentOverlay == null && translationsView == null && currentPage?.translation != null && currentPage.translatedStream == null) {
                        addTranslationsView(currentPage, force = true)
                    } else {
                        translationsView?.show()
                    }
                } else {
                    overlayView.setRenderOverlay(false)
                    translationsView?.hide()
                }
            }.launchIn(scope)
        }
        loadJob?.cancel()
        loadJob = scope.launch { loadPageAndProcessStatus() }
        refreshLayoutParams()
    }

    fun manualTranslationPosition(viewX: Float, viewY: Float): ManualTranslationPosition? =
        frame.manualTranslationPosition(viewX, viewY)

    fun openTranslationBlockEditorAt(viewX: Float, viewY: Float): Boolean {
        val currentPage = page ?: return false
        if (!showTranslations || currentPage.translationEditor == null) return false
        val pos = manualTranslationPosition(viewX, viewY) ?: return false
        val existing = currentPage.translation
        if (existing == null) {
            val loader = currentPage.lazyTranslationLoader ?: return false
            scope.launch {
                val loaded = withIOContext { loader() } ?: return@launch
                if (this@WebtoonPageHolder.page !== currentPage) return@launch
                currentPage.translation = loaded
                val usePreRendered = currentPage.renderedTranslationReady && currentPage.translatedStream != null
                ensureComposeEditorView(currentPage, loaded, renderOverlay = !usePreRendered && overlayView.currentOverlay == null)
                val (sx, sy) = scaledEditorCoords(pos, loaded)
                translationsView?.openBlockEditorAt(sx, sy)
            }
            return false
        }
        val usePreRendered = currentPage.renderedTranslationReady && currentPage.translatedStream != null
        ensureComposeEditorView(currentPage, existing, renderOverlay = !usePreRendered && overlayView.currentOverlay == null)
        val (sx, sy) = scaledEditorCoords(pos, existing)
        return translationsView?.openBlockEditorAt(sx, sy) == true
    }

    private fun ensureComposeEditorView(
        expectedPage: ReaderPage,
        translation: eu.kanade.translation.model.PageTranslation,
        renderOverlay: Boolean,
    ) {
        if (page !== expectedPage) return
        if (translationsView == null) {
            translationsView = WebtoonTranslationsView(
                context = context,
                translation = translation,
                font = font,
                editor = expectedPage.translationEditor,
            ).apply {
                this.renderOverlay = renderOverlay
                this.onPageBlocksMutated = {
                    if (expectedPage.renderedTranslationReady) {
                        triggerEditedWebpRefresh(expectedPage)
                    } else {
                        triggerEditedLiveOverlayRefresh(expectedPage)
                    }
                }
            }
            translationPageIndex = expectedPage.index
            frame.addView(translationsView, MATCH_PARENT, MATCH_PARENT)
        } else {
            translationsView?.renderOverlay = renderOverlay
        }
        if (showTranslations) translationsView?.show() else translationsView?.hide()
    }

    private fun triggerEditedLiveOverlayRefresh(expectedPage: ReaderPage) {
        val tr = expectedPage.translation ?: return
        val options = TranslatedPageRenderer.RenderOptions(font = font)
        overlayPrepareJob?.cancel()
        overlayPrepareJob = scope.launch {
            val prepared = withContext(Dispatchers.Default) {
                TranslatedPageRenderer.prepareLiveOverlay(
                    context = context,
                    page = tr,
                    openSourceStream = expectedPage.stream,
                    options = options,
                )
            }
            if (this@WebtoonPageHolder.page !== expectedPage) return@launch
            expectedPage.preparedLiveOverlay = prepared
            if (prepared != null && prepared.blocksRendered > 0) {
                translationsView?.renderOverlay = false
                attachOrUpdateOverlayView(expectedPage, prepared)
            } else {
                overlayView.clearOverlay()
                translationsView?.renderOverlay = true
                translationsView?.refreshContent(tr)
            }
        }
    }

    private fun scaledEditorCoords(
        pos: ManualTranslationPosition,
        translation: eu.kanade.translation.model.PageTranslation,
    ): Pair<Float, Float> {
        val sx = if (pos.pageWidth > 0f && translation.imgWidth > 0f) {
            pos.x * (translation.imgWidth / pos.pageWidth)
        } else {
            pos.x
        }
        val sy = if (pos.pageHeight > 0f && translation.imgHeight > 0f) {
            pos.y * (translation.imgHeight / pos.pageHeight)
        } else {
            pos.y
        }
        return sx to sy
    }

    private fun triggerEditedWebpRefresh(expectedPage: ReaderPage) {
        val rerender = expectedPage.translationEditor?.rerenderPage ?: return
        val tr = expectedPage.translation ?: return
        val streamFn = expectedPage.stream ?: return
        if (!expectedPage.renderedTranslationReady) return
        // Instant UI overlay feedback (0ms) while re-baking WebP asynchronously off the main thread.
        applyOverlayRefresh(expectedPage)
        rerenderJob?.cancel()
        rerenderJob = scope.launch {
            val updatedStream = withIOContext { rerender(expectedPage.index, tr, streamFn) }
            if (updatedStream != null && this@WebtoonPageHolder.page === expectedPage) {
                expectedPage.translatedStream = updatedStream
                expectedPage.renderedTranslationReady = true
                expectedPage.renderedVersion++
                clearTranslationsView()
                setImage(expectedPage)
            }
        }
    }

    fun refreshTranslationOverlay(forceOverlay: Boolean = false) {
        val currentPage = page ?: return
        if (currentPage.renderedTranslationReady && currentPage.translatedStream != null) {
            clearTranslationsView()
            scope.launch { setImage(currentPage) }
            return
        }
        if (currentPage.translation == null && currentPage.lazyTranslationLoader != null) {
            scope.launch {
                val loaded = withIOContext { currentPage.lazyTranslationLoader?.invoke() }
                if (this@WebtoonPageHolder.page !== currentPage) return@launch
                currentPage.translation = loaded
                applyOverlayRefresh(currentPage)
            }
            return
        }
        applyOverlayRefresh(currentPage)
    }

    private fun applyOverlayRefresh(currentPage: ReaderPage) {
        val prepared = currentPage.preparedLiveOverlay
        if (prepared != null && translationsView == null) {
            if (overlayView.currentOverlay === prepared) {
                overlayView.setRenderOverlay(showTranslations)
                return
            }
            attachOrUpdateOverlayView(currentPage, prepared)
            return
        }
        if (translationsView == null) {
            addTranslationsView(currentPage, force = true, renderOverlay = true)
        } else {
            translationsView?.renderOverlay = true
            translationsView?.refreshContent(currentPage.translation)
        }
        if (showTranslations) translationsView?.show()
    }

    private fun refreshLayoutParams() {
        val targetBottom = if (!viewer.isContinuous) 15.dpToPx else 0
        val targetPad = viewer.recycler.sidePaddingPixels
        val existing = frame.layoutParams as? FrameLayout.LayoutParams
        if (existing != null) {
            if (existing.width == MATCH_PARENT &&
                existing.height == WRAP_CONTENT &&
                existing.bottomMargin == targetBottom &&
                existing.marginStart == targetPad &&
                existing.marginEnd == targetPad
            ) {
                return
            }
            existing.width = MATCH_PARENT
            existing.height = WRAP_CONTENT
            existing.bottomMargin = targetBottom
            existing.marginStart = targetPad
            existing.marginEnd = targetPad
            frame.requestLayout()
            return
        }
        frame.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply {
            bottomMargin = targetBottom
            marginEnd = targetPad
            marginStart = targetPad
        }
    }

    internal fun refreshHorizontalMargins(): Boolean {
        val marginPx = viewer.recycler.sidePaddingPixels
        val lp = frame.layoutParams as? ViewGroup.MarginLayoutParams ?: return false
        if (lp.marginStart == marginPx && lp.marginEnd == marginPx) return false
        lp.marginStart = marginPx
        lp.marginEnd = marginPx
        frame.requestLayout()
        return true
    }

    override fun recycle() {
        val hadInFlight = loadJob?.isActive == true || overlayPrepareJob?.isActive == true
        if (hadInFlight) {
            PreparedOverlayCache.recordCancelledOnRecycle()
        }
        loadJob?.cancel()
        loadJob = null
        showTranslationsJob?.cancel()
        showTranslationsJob = null
        pendingDeferredOverlay = false
        pendingDeferredDecode = false
        clearTranslationsView()
        page = null
        loadedPageIndex = -1
        loadedUsePreRendered = null
        loadedRenderedVersion = -1
        removeErrorLayout()
        frame.recycle()
        progressIndicator.setProgress(0)
        progressContainer.isVisible = true
    }

    internal fun onFastFlingEnded() {
        val currentPage = page ?: return
        if (pendingDeferredDecode) {
            pendingDeferredDecode = false
            loadJob?.cancel()
            loadJob = scope.launch { loadPageAndProcessStatus() }
            return
        }
        if (pendingDeferredOverlay && showTranslations) {
            pendingDeferredOverlay = false
            addTranslationsView(currentPage)
        }
    }

    private fun overlayCacheKey(expectedPage: ReaderPage): String =
        "${expectedPage.chapter.chapter.id ?: expectedPage.chapter.hashCode()}:${expectedPage.index}:v${expectedPage.renderedVersion}:${font.name}"

    private fun clearTranslationsView() {
        overlayPrepareJob?.cancel()
        overlayPrepareJob = null
        overlayView.clearOverlay()
        translationsView?.let { frame.removeView(it) }
        translationsView = null
        translationPageIndex = null
    }

    private suspend fun loadPageAndProcessStatus() {
        val page = page ?: return
        val loader = page.chapter.pageLoader ?: return
        supervisorScope {
            launchIO { loader.loadPage(page) }
            page.statusFlow.collectLatest { state ->
                // Ignore emissions from a page that no longer owns this recycled holder.
                if (this@WebtoonPageHolder.page !== page) return@collectLatest
                when (state) {
                    Page.State.Queue -> setQueued()
                    Page.State.LoadPage -> setLoading()
                    Page.State.DownloadImage -> {
                        setDownloading()
                        page.progressFlow.collectLatest { value ->
                            if (this@WebtoonPageHolder.page === page) progressIndicator.setProgress(value)
                        }
                    }
                    Page.State.Ready -> {
                        setImage(page)
                        if (showTranslations && page.renderedTranslationReady && page.translatedStream != null) {
                            clearTranslationsView()
                        } else {
                            addTranslationsView(page)
                        }
                    }
                    is Page.State.Error -> setError(state.error)
                }
            }
        }
    }

    private fun setQueued() {
        progressContainer.isVisible = true
        progressIndicator.show()
        removeErrorLayout()
    }

    private fun setLoading() {
        progressContainer.isVisible = true
        progressIndicator.show()
        removeErrorLayout()
    }

    private fun setDownloading() {
        progressContainer.isVisible = true
        progressIndicator.show()
        removeErrorLayout()
    }

    private suspend fun setImage(expectedPage: ReaderPage) {
        val usePreRendered = showTranslations && expectedPage.translatedStream != null
        val targetVersion = expectedPage.renderedVersion
        if (loadedPageIndex == expectedPage.index &&
            loadedUsePreRendered == usePreRendered &&
            loadedRenderedVersion == targetVersion
        ) {
            return
        }
        progressIndicator.setProgress(0)
        val streamFn = (if (usePreRendered) expectedPage.translatedStream else expectedPage.stream) ?: return
        if (viewer.isFastFlinging) {
            pendingDeferredDecode = true
            PreparedOverlayCache.recordDeferredDuringFling()
            viewer.fastFlingFlow.first { !it }
            if (page !== expectedPage) return
            pendingDeferredDecode = false
        }
        try {
            val (source, isAnimated) = withIOContext {
                val source = streamFn().use { process(Buffer().readFrom(it)) }
                Pair(source, if (usePreRendered) false else ImageUtil.isAnimatedAndSupported(source))
            }
            withUIContext {
                // The holder may have been rebound while image decoding was running.
                if (page !== expectedPage) return@withUIContext
                frame.setImage(
                    source,
                    isAnimated,
                    ReaderPageImageView.Config(
                        zoomDuration = viewer.config.doubleTapAnimDuration,
                        minimumScaleType = SubsamplingScaleImageView.SCALE_TYPE_FIT_WIDTH,
                        cropBorders = viewer.config.imageCropBorders,
                    ),
                )
                loadedPageIndex = expectedPage.index
                loadedUsePreRendered = usePreRendered
                loadedRenderedVersion = targetVersion
                removeErrorLayout()
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
            withUIContext {
                if (page === expectedPage) {
                    loadedPageIndex = -1
                    loadedUsePreRendered = null
                    setError(e)
                }
            }
        }
    }

    private fun process(imageSource: BufferedSource): BufferedSource {
        val base = when {
            viewer.config.dualPageRotateToFit -> rotateDualPage(imageSource)
            viewer.config.dualPageSplit && ImageUtil.isWideImage(imageSource) -> {
                val upperSide = if (viewer.config.dualPageInvert) ImageUtil.Side.LEFT else ImageUtil.Side.RIGHT
                ImageUtil.splitAndMerge(imageSource, upperSide)
            }
            else -> imageSource
        }
        return eu.kanade.tachiyomi.ui.reader.viewer.ReaderImageEnhancer.enhanceStreamIfNeeded(
            base,
            viewer.config.imageEnhancementConfig,
        )
    }

    private fun rotateDualPage(imageSource: BufferedSource): BufferedSource {
        val isDoublePage = ImageUtil.isWideImage(imageSource)
        return if (isDoublePage) {
            val rotation = if (viewer.config.dualPageRotateToFitInvert) -90f else 90f
            ImageUtil.rotateImage(imageSource, rotation)
        } else {
            imageSource
        }
    }

    private fun setError(error: Throwable?) {
        progressContainer.isVisible = false
        initErrorLayout(error)
        overlayView.setRenderOverlay(false)
        translationsView?.hide()
    }

    private fun onImageDecoded() {
        progressContainer.isVisible = false
        removeErrorLayout()
        if (translationPageIndex == page?.index) {
            overlayView.setRenderOverlay(showTranslations)
            translationsView?.show()
        }
    }

    private fun attachOrUpdateOverlayView(
        expectedPage: ReaderPage,
        prepared: eu.kanade.translation.presentation.PreparedTranslationOverlay,
    ) {
        if (page !== expectedPage) return
        overlayView.setPreparedOverlay(prepared)
        overlayView.setRenderOverlay(showTranslations)
        if (frame.childCount > 0 && frame.getChildAt(frame.childCount - 1) !== overlayView) {
            overlayView.bringToFront()
        }
        translationPageIndex = expectedPage.index
    }

    private fun addTranslationsView(
        expectedPage: ReaderPage,
        force: Boolean = false,
        renderOverlay: Boolean = !(expectedPage.renderedTranslationReady && expectedPage.translatedStream != null),
    ) {
        if (page !== expectedPage) return
        val hasPreRenderedPage = showTranslations &&
            expectedPage.renderedTranslationReady &&
            expectedPage.translatedStream != null
        if (hasPreRenderedPage) {
            // Downloaded/pre-rendered pages display their baked WebP directly with ZERO overlay
            // compositions during scroll or fling.
            clearTranslationsView()
            return
        }
        if (!force && showTranslations && expectedPage.translatedStream != null) {
            clearTranslationsView()
            return
        }
        val translation = expectedPage.translation ?: run {
            clearTranslationsView()
            return
        }
        clearTranslationsView()
        if (renderOverlay) {
            val cacheKey = overlayCacheKey(expectedPage)
            val prepared = expectedPage.preparedLiveOverlay
                ?: PreparedOverlayCache.get(context, cacheKey)?.also { expectedPage.preparedLiveOverlay = it }
            if (prepared != null) {
                attachOrUpdateOverlayView(expectedPage, prepared)
                return
            }
            if (translation.blocks.isNotEmpty()) {
                // During high-speed fling, never decode/render overlays for intermediate pages passing
                // through the viewport for milliseconds. Defer until fling settles or holder recycles.
                if (viewer.isFastFlinging) {
                    pendingDeferredOverlay = true
                    PreparedOverlayCache.recordDeferredDuringFling()
                    overlayPrepareJob = scope.launch {
                        viewer.fastFlingFlow.first { !it }
                        if (this@WebtoonPageHolder.page !== expectedPage) return@launch
                        pendingDeferredOverlay = false
                        addTranslationsView(expectedPage, force = force, renderOverlay = true)
                    }
                    return
                }
                val options = TranslatedPageRenderer.RenderOptions(font = font)
                overlayPrepareJob = scope.launch {
                    val computed = withContext(Dispatchers.Default) {
                        TranslatedPageRenderer.prepareLiveOverlay(
                            context = context,
                            page = translation,
                            openSourceStream = expectedPage.stream,
                            options = options,
                        )
                    }
                    if (this@WebtoonPageHolder.page !== expectedPage) return@launch
                    if (computed != null) {
                        PreparedOverlayCache.recordOverlayComposition()
                        expectedPage.preparedLiveOverlay = computed
                        PreparedOverlayCache.put(context, cacheKey, computed)
                        attachOrUpdateOverlayView(expectedPage, computed)
                    }
                }
                return
            }
        }
        translationsView = WebtoonTranslationsView(
            context = context,
            translation = translation,
            font = font,
            editor = expectedPage.translationEditor,
        ).apply {
            this.renderOverlay = renderOverlay
            this.onPageBlocksMutated = { triggerEditedWebpRefresh(expectedPage) }
        }
        translationPageIndex = expectedPage.index
        if (!showTranslations) translationsView?.hide()
        frame.addView(translationsView, MATCH_PARENT, MATCH_PARENT)
    }

    private fun createProgressIndicator(): ReaderProgressIndicator {
        progressContainer = FrameLayout(context)
        frame.addView(progressContainer, MATCH_PARENT, parentHeight)
        val progress = ReaderProgressIndicator(context).apply {
            updateLayoutParams<FrameLayout.LayoutParams> { updateMargins(top = parentHeight / 4) }
        }
        progressContainer.addView(progress)
        return progress
    }

    private fun initErrorLayout(error: Throwable?): ReaderErrorBinding {
        if (errorLayout == null) {
            errorLayout = ReaderErrorBinding.inflate(LayoutInflater.from(context), frame, true)
            errorLayout?.root?.layoutParams = FrameLayout.LayoutParams(MATCH_PARENT, (parentHeight * 0.8).toInt())
            errorLayout?.actionRetry?.setOnClickListener { page?.let { it.chapter.pageLoader?.retryPage(it) } }
        }
        val imageUrl = page?.imageUrl
        errorLayout?.actionOpenInWebView?.isVisible = imageUrl != null
        if (imageUrl != null && imageUrl.startsWith("http", true)) {
            errorLayout?.actionOpenInWebView?.setOnClickListener {
                context.startActivity(WebViewActivity.newIntent(context, imageUrl))
            }
        }
        return errorLayout!!
    }

    private fun removeErrorLayout() {
        errorLayout?.let {
            frame.removeView(it.root)
            errorLayout = null
        }
    }
}
