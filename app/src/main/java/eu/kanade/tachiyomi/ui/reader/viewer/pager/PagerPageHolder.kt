package eu.kanade.tachiyomi.ui.reader.viewer.pager

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.PointF
import android.view.LayoutInflater
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.core.view.isVisible
import com.davemorrissey.labs.subscaleview.SubsamplingScaleImageView
import eu.kanade.tachiyomi.databinding.ReaderErrorBinding
import eu.kanade.tachiyomi.source.model.Page
import eu.kanade.tachiyomi.ui.reader.model.InsertPage
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderPageImageView
import eu.kanade.tachiyomi.ui.reader.viewer.ReaderProgressIndicator
import eu.kanade.tachiyomi.ui.webview.WebViewActivity
import eu.kanade.tachiyomi.widget.ViewPagerAdapter
import eu.kanade.translation.data.TranslationFont
import eu.kanade.translation.presentation.PagerTranslationsView
import eu.kanade.translation.presentation.PreparedOverlayCache
import eu.kanade.translation.presentation.TranslatedPageRenderer
import eu.kanade.translation.presentation.WebtoonTranslationOverlayView
import eu.kanade.translation.presentation.WebtoonTranslationsView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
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

/**
 * View of the ViewPager that contains a page of a chapter.
 */
@SuppressLint("ViewConstructor")
class PagerPageHolder(
    readerThemedContext: Context,
    val viewer: PagerViewer,
    val page: ReaderPage,
    // TachiyomiAT
    translationPreferences: TranslationPreferences = Injekt.get(),
    private val font: TranslationFont = TranslationFont.fromPref(translationPreferences.translationFont()),
    readerPreferences: ReaderPreferences = Injekt.get(),
) : ReaderPageImageView(readerThemedContext), ViewPagerAdapter.PositionableView {

    // TachiyomiAT
    private var showTranslations = true
    private var translationsView: PagerTranslationsView? = null
    private var nativeOverlayView: WebtoonTranslationOverlayView? = null
    private var overlayPrepareJob: Job? = null
    private val reusableTranslationCoord = PointF()

    /**
     * Item that identifies this view. Needed by the adapter to not recreate views.
     */
    override val item
        get() = page

    /**
     * Loading progress bar to indicate the current progress.
     */
    private var progressIndicator: ReaderProgressIndicator? = null // = ReaderProgressIndicator(readerThemedContext)

    /**
     * Error layout to show when the image fails to load.
     */
    private var errorLayout: ReaderErrorBinding? = null

    private val scope = MainScope()

    /**
     * Job for loading the page and processing changes to the page's status.
     */
    private var loadJob: Job? = null
    private var rerenderJob: Job? = null

    init {
        loadJob = scope.launch { loadPageAndProcessStatus() }
        // TachiyomiAT
        showTranslations = readerPreferences.showTranslations.get()
        readerPreferences.showTranslations.changes().onEach {
            val changed = showTranslations != it
            showTranslations = it
            if (changed && page.translatedStream != null) {
                translationsView?.let { v -> removeView(v); translationsView = null }
                nativeOverlayView?.clearOverlay()
                setImage()
            } else if (it) {
                nativeOverlayView?.setRenderOverlay(true)
                if (nativeOverlayView?.currentOverlay == null && translationsView == null && page.translation != null && page.translatedStream == null) {
                    addTranslationsView(force = true)
                } else {
                    translationsView?.show()
                }
            } else {
                nativeOverlayView?.setRenderOverlay(false)
                translationsView?.hide()
            }
        }.launchIn(scope)
    }

    /**
     * Called when this view is detached from the window. Unsubscribes any active subscription.
     */
    @SuppressLint("ClickableViewAccessibility")
    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        if (loadJob?.isActive == true || overlayPrepareJob?.isActive == true) {
            PreparedOverlayCache.recordCancelledOnRecycle()
        }
        overlayPrepareJob?.cancel()
        overlayPrepareJob = null
        loadJob?.cancel()
        loadJob = null
        scope.cancel()
    }

    private fun initProgressIndicator() {
        if (progressIndicator == null) {
            progressIndicator = ReaderProgressIndicator(context)
            addView(progressIndicator)
        }
    }

    /**
     * Loads the page and processes changes to the page's status.
     *
     * Returns immediately if the page has no PageLoader.
     * Otherwise, this function does not return. It will continue to process status changes until
     * the Job is cancelled.
     */
    private suspend fun loadPageAndProcessStatus() {
        val loader = page.chapter.pageLoader ?: return

        supervisorScope {
            launchIO {
                loader.loadPage(page)
            }
            page.statusFlow.collectLatest { state ->
                when (state) {
                    Page.State.Queue -> setQueued()
                    Page.State.LoadPage -> setLoading()
                    Page.State.DownloadImage -> {
                        setDownloading()
                        page.progressFlow.collectLatest { value ->
                            progressIndicator?.setProgress(value)
                        }
                    }
                    Page.State.Ready -> {
                        setImage()
                        // TachiyomiAT
                        if (showTranslations && page.renderedTranslationReady && page.translatedStream != null) {
                            removeView(translationsView)
                            translationsView = null
                        } else {
                            addTranslationsView()
                        }
                    }
                    is Page.State.Error -> setError(state.error)
                }
            }
        }
    }

    /**
     * Called when the page is queued.
     */
    private fun setQueued() {
        initProgressIndicator()
        progressIndicator?.show()
        removeErrorLayout()
    }

    /**
     * Called when the page is loading.
     */
    private fun setLoading() {
        initProgressIndicator()
        progressIndicator?.show()
        removeErrorLayout()
    }

    /**
     * Called when the page is downloading.
     */
    private fun setDownloading() {
        initProgressIndicator()
        progressIndicator?.show()
        removeErrorLayout()
    }

    /**
     * Called when the page is ready.
     */
    private suspend fun setImage() {
        progressIndicator?.setProgress(0)

        val usePreRendered = showTranslations && page.translatedStream != null
        val streamFn = (if (usePreRendered) page.translatedStream else page.stream) ?: return

        try {
            val (source, isAnimated, background) = withIOContext {
                val source = streamFn().use { process(item, Buffer().readFrom(it)) }
                val isAnimated = if (usePreRendered) false else ImageUtil.isAnimatedAndSupported(source)
                val background = if (!isAnimated && viewer.config.automaticBackground) {
                    ImageUtil.chooseBackground(context, source.peek().inputStream())
                } else {
                    null
                }
                Triple(source, isAnimated, background)
            }
            withUIContext {
                setImage(
                    source,
                    isAnimated,
                    Config(
                        zoomDuration = viewer.config.doubleTapAnimDuration,
                        minimumScaleType = viewer.config.imageScaleType,
                        cropBorders = viewer.config.imageCropBorders,
                        zoomStartPosition = viewer.config.imageZoomType,
                        landscapeZoom = viewer.config.landscapeZoom,
                    ),
                )
                if (!isAnimated) {
                    pageBackground = background
                }
                removeErrorLayout()
            }
        } catch (e: Throwable) {
            logcat(LogPriority.ERROR, e)
            withUIContext {
                setError(e)
            }
        }
    }

    private fun process(page: ReaderPage, imageSource: BufferedSource): BufferedSource {
        val base = when {
            viewer.config.dualPageRotateToFit -> rotateDualPage(imageSource)
            !viewer.config.dualPageSplit -> imageSource
            page is InsertPage -> splitInHalf(imageSource)
            !ImageUtil.isWideImage(imageSource) -> imageSource
            else -> {
                onPageSplit(page)
                splitInHalf(imageSource)
            }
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

    private fun splitInHalf(imageSource: BufferedSource): BufferedSource {
        var side = when {
            viewer is L2RPagerViewer && page is InsertPage -> ImageUtil.Side.RIGHT
            viewer !is L2RPagerViewer && page is InsertPage -> ImageUtil.Side.LEFT
            viewer is L2RPagerViewer && page !is InsertPage -> ImageUtil.Side.LEFT
            viewer !is L2RPagerViewer && page !is InsertPage -> ImageUtil.Side.RIGHT
            else -> error("We should choose a side!")
        }

        if (viewer.config.dualPageInvert) {
            side = when (side) {
                ImageUtil.Side.RIGHT -> ImageUtil.Side.LEFT
                ImageUtil.Side.LEFT -> ImageUtil.Side.RIGHT
            }
        }

        return ImageUtil.splitInHalf(imageSource, side)
    }

    private fun onPageSplit(page: ReaderPage) {
        val newPage = InsertPage(page)
        viewer.onPageSplit(page, newPage)
    }

    /**
     * Called when the page has an error.
     */
    private fun setError(error: Throwable?) {
        progressIndicator?.hide()
        showErrorLayout(error)
        // TachiyomiAT
        translationsView?.hide()
    }

    override fun onImageLoaded() {
        super.onImageLoaded()
        progressIndicator?.hide()
        // TachiyomiAT
        (pageView as? SubsamplingScaleImageView)?.let(::updateTranslationCoords)
        // TachiyomiAT
        translationsView?.show()
    }

    /**
     * Called when an image fails to decode.
     */
    override fun onImageLoadError(error: Throwable?) {
        super.onImageLoadError(error)
        setError(error)
        // TachiyomiAT
        translationsView?.hide()
    }

    /**
     * Called when an image is zoomed in/out.
     */
    override fun onScaleChanged(newScale: Float) {
        super.onScaleChanged(newScale)
        viewer.activity.hideMenu()
        // TachiyomiAT
        (pageView as? SubsamplingScaleImageView)?.let(::updateTranslationCoords)
    }

    // TachiyomiAT
    override fun onCenterChanged(newCenter: PointF?) {
        super.onCenterChanged(newCenter)
        (pageView as? SubsamplingScaleImageView)?.let(::updateTranslationCoords)
    }

    fun openTranslationBlockEditorAt(viewX: Float, viewY: Float): Boolean {
        if (!showTranslations || page.translationEditor == null) return false
        val pos = manualTranslationPosition(viewX, viewY) ?: return false
        val existing = page.translation
        if (existing == null) {
            val loader = page.lazyTranslationLoader ?: return false
            scope.launch {
                val loaded = withIOContext { loader() } ?: return@launch
                page.translation = loaded
                val usePreRendered = page.renderedTranslationReady && page.translatedStream != null
                if (translationsView == null) {
                    addTranslationsView(force = true, renderOverlay = !usePreRendered)
                }
                val (sx, sy) = scaledEditorCoords(pos, loaded)
                translationsView?.openBlockEditorAt(sx, sy)
            }
            return false
        }
        val usePreRendered = page.renderedTranslationReady && page.translatedStream != null
        if (translationsView == null) {
            addTranslationsView(force = true, renderOverlay = !usePreRendered)
        } else {
            translationsView?.renderOverlay = !usePreRendered
        }
        val (sx, sy) = scaledEditorCoords(pos, existing)
        return translationsView?.openBlockEditorAt(sx, sy) == true
    }

    private fun scaledEditorCoords(
        pos: eu.kanade.translation.model.ManualTranslationPosition,
        tr: eu.kanade.translation.model.PageTranslation,
    ): Pair<Float, Float> {
        val sx = if (pos.pageWidth > 0f && tr.imgWidth > 0f) pos.x * (tr.imgWidth / pos.pageWidth) else pos.x
        val sy = if (pos.pageHeight > 0f && tr.imgHeight > 0f) pos.y * (tr.imgHeight / pos.pageHeight) else pos.y
        return sx to sy
    }

    private fun triggerEditedWebpRefresh() {
        val rerender = page.translationEditor?.rerenderPage ?: return
        val tr = page.translation ?: return
        val streamFn = page.stream ?: return
        if (!page.renderedTranslationReady) return
        // Show the edited Compose overlay immediately (0ms UI feedback) while re-baking WebP in background.
        applyPagerOverlayRefresh()
        rerenderJob?.cancel()
        rerenderJob = scope.launch {
            val updatedStream = withIOContext { rerender(page.index, tr, streamFn) }
            if (updatedStream != null) {
                page.translatedStream = updatedStream
                page.renderedTranslationReady = true
                page.renderedVersion++
                removeView(translationsView)
                translationsView = null
                setImage()
            }
        }
    }

    fun isTouchOnTranslationBlock(viewX: Float, viewY: Float): Boolean {
        if (!showTranslations || page.translationEditor == null) return false
        val translation = page.translation ?: return false
        val pos = manualTranslationPosition(viewX, viewY) ?: return false
        return translation.blocks.any { block ->
            val r =
                block.layoutRegion
                    ?: eu.kanade.translation.model.TranslationRegion(block.x, block.y, block.width, block.height)
            pos.x in r.x..(r.x + r.width) && pos.y in r.y..(r.y + r.height)
        }
    }

    private fun ensureNativeOverlayView(): WebtoonTranslationOverlayView {
        nativeOverlayView?.let { return it }
        return WebtoonTranslationOverlayView(context).also { v ->
            nativeOverlayView = v
            v.pivotX = 0f
            v.pivotY = 0f
            addView(v, LayoutParams(MATCH_PARENT, MATCH_PARENT))
        }
    }

    private fun overlayCacheKey(): String =
        "${page.chapter.chapter.id ?: page.chapter.hashCode()}:${page.index}:v${page.renderedVersion}:${font.name}"

    private fun attachPreparedNativeOverlay(prepared: eu.kanade.translation.presentation.PreparedTranslationOverlay) {
        val view = ensureNativeOverlayView()
        val refW = (this.width.takeIf { it > 0 } ?: resources.displayMetrics.widthPixels).coerceAtLeast(1)
        val targetH = if (prepared.imgWidth > 0f && prepared.imgHeight > 0f) {
            (refW * (prepared.imgHeight / prepared.imgWidth)).toInt().coerceAtLeast(1)
        } else {
            MATCH_PARENT
        }
        val lp = view.layoutParams
        if (lp == null || lp.width != refW || lp.height != targetH) {
            view.layoutParams = LayoutParams(refW, targetH)
        }
        view.setPreparedOverlay(prepared)
        view.setRenderOverlay(showTranslations)
        (pageView as? SubsamplingScaleImageView)?.let(::updateTranslationCoords)
    }

    // TachiyomiAT
    private fun addTranslationsView(
        force: Boolean = false,
        renderOverlay: Boolean = !(page.renderedTranslationReady && page.translatedStream != null),
    ) {
        if (page.translation == null) return
        if (!force && showTranslations && page.translatedStream != null) {
            removeView(translationsView)
            translationsView = null
            nativeOverlayView?.clearOverlay()
            return
        }
        removeView(translationsView)
        translationsView = null
        val tr = page.translation!!
        // Fast path: use off-UI prepared native overlay with zero Compose/StaticLayout recomposition on pinch-to-zoom.
        if (renderOverlay && !force && tr.blocks.isNotEmpty()) {
            val cacheKey = overlayCacheKey()
            val cached = page.preparedLiveOverlay ?: PreparedOverlayCache.get(context, cacheKey)?.also { page.preparedLiveOverlay = it }
            if (cached != null) {
                attachPreparedNativeOverlay(cached)
                return
            }
            overlayPrepareJob?.cancel()
            val options = TranslatedPageRenderer.RenderOptions(font = font)
            overlayPrepareJob = scope.launch {
                val prepared = withContext(Dispatchers.Default) {
                    TranslatedPageRenderer.prepareLiveOverlay(
                        context = context,
                        page = tr,
                        openSourceStream = page.stream,
                        options = options,
                    )
                }
                if (prepared != null && prepared.blocksRendered > 0) {
                    page.preparedLiveOverlay = prepared
                    PreparedOverlayCache.put(context, cacheKey, prepared)
                    attachPreparedNativeOverlay(prepared)
                }
            }
            return
        }
        nativeOverlayView?.clearOverlay()
        translationsView = PagerTranslationsView(
            context = context,
            translation = tr,
            font = font,
            editor = page.translationEditor,
        ).apply {
            this.renderOverlay = renderOverlay
            this.onPageBlocksMutated = { triggerEditedWebpRefresh() }
        }
        if (!showTranslations) translationsView?.hide()
        addView(translationsView, MATCH_PARENT, MATCH_PARENT)
        (pageView as? SubsamplingScaleImageView)?.let(::updateTranslationCoords)
    }

    fun refreshTranslationOverlay(forceOverlay: Boolean = false) {
        if (page.renderedTranslationReady && page.translatedStream != null) {
            removeView(translationsView)
            translationsView = null
            scope.launch { setImage() }
            return
        }
        if (page.translation == null && page.lazyTranslationLoader != null) {
            scope.launch {
                page.translation = withIOContext { page.lazyTranslationLoader?.invoke() }
                applyPagerOverlayRefresh()
            }
            return
        }
        applyPagerOverlayRefresh()
    }

    private fun applyPagerOverlayRefresh() {
        if (translationsView == null) {
            addTranslationsView(force = true, renderOverlay = true)
        } else {
            translationsView?.renderOverlay = true
            translationsView?.refreshContent(page.translation)
        }
        (pageView as? SubsamplingScaleImageView)?.let(::updateTranslationCoords)
        post { (pageView as? SubsamplingScaleImageView)?.let(::updateTranslationCoords) }
        if (showTranslations) translationsView?.show()
    }

    // TachiyomiAT
    private fun updateTranslationCoords(vi: SubsamplingScaleImageView) {
        if (!vi.isReady || vi.scale <= 0f) return
        if (page.translation == null || (page.renderedTranslationReady && showTranslations)) return
        val coords = vi.sourceToViewCoord(0f, 0f, reusableTranslationCoord)
        val overlay = nativeOverlayView
        val prepared = overlay?.currentOverlay
        if (overlay != null && prepared != null && coords != null && overlay.width > 0 && prepared.imgWidth > 0f) {
            val sWidth = vi.sWidth.toFloat().coerceAtLeast(1f)
            val viewImgScale = (sWidth * vi.scale) / overlay.width.toFloat()
            overlay.pivotX = 0f
            overlay.pivotY = 0f
            overlay.translationX = coords.x
            overlay.translationY = coords.y
            overlay.scaleX = viewImgScale
            overlay.scaleY = viewImgScale
            return
        }
        if (coords != null) {
            val prev = translationsView?.viewTLState?.value
            if (prev == null || kotlin.math.abs(prev.x - coords.x) > 0.5f || kotlin.math.abs(prev.y - coords.y) > 0.5f) {
                translationsView?.viewTLState?.value = PointF(coords.x, coords.y)
            }
        }
        val curScale = vi.scale
        if (translationsView?.scaleState?.value != curScale) {
            translationsView?.scaleState?.value = curScale
        }
    }

    private fun showErrorLayout(error: Throwable?): ReaderErrorBinding {
        if (errorLayout == null) {
            errorLayout = ReaderErrorBinding.inflate(LayoutInflater.from(context), this, true)
            errorLayout?.actionRetry?.viewer = viewer
            errorLayout?.actionRetry?.setOnClickListener {
                page.chapter.pageLoader?.retryPage(page)
            }
        }

        val imageUrl = page.imageUrl
        errorLayout?.actionOpenInWebView?.isVisible = imageUrl != null
        if (imageUrl != null) {
            if (imageUrl.startsWith("http", true)) {
                errorLayout?.actionOpenInWebView?.viewer = viewer
                errorLayout?.actionOpenInWebView?.setOnClickListener {
                    val intent = WebViewActivity.newIntent(context, imageUrl)
                    context.startActivity(intent)
                }
            }
        }

        errorLayout?.root?.isVisible = true
        return errorLayout!!
    }

    /**
     * Removes the decode error layout from the holder, if found.
     */
    private fun removeErrorLayout() {
        errorLayout?.root?.isVisible = false
        errorLayout = null
    }
}
