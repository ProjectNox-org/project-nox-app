package eu.kanade.tachiyomi.ui.reader.viewer.webtoon

import android.graphics.PointF
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import androidx.core.app.ActivityCompat
import androidx.core.view.isGone
import androidx.core.view.isVisible
import androidx.recyclerview.widget.RecyclerView
import androidx.recyclerview.widget.WebtoonLayoutManager
import eu.kanade.tachiyomi.data.download.DownloadManager
import eu.kanade.tachiyomi.ui.reader.ReaderActivity
import eu.kanade.tachiyomi.ui.reader.model.ChapterTransition
import eu.kanade.tachiyomi.ui.reader.model.ReaderPage
import eu.kanade.tachiyomi.ui.reader.model.ViewerChapters
import eu.kanade.tachiyomi.ui.reader.setting.ReaderPreferences
import eu.kanade.tachiyomi.ui.reader.viewer.Viewer
import eu.kanade.tachiyomi.ui.reader.viewer.ViewerNavigation.NavigationRegion
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import tachiyomi.core.common.util.system.logcat
import uy.kohesive.injekt.Injekt
import uy.kohesive.injekt.api.get
import uy.kohesive.injekt.injectLazy
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Implementation of a [Viewer] to display pages with a [RecyclerView].
 */
class WebtoonViewer(val activity: ReaderActivity, val isContinuous: Boolean = true) : Viewer {

    val downloadManager: DownloadManager by injectLazy()

    private val scope = MainScope()
    private val readerPreferences = Injekt.get<ReaderPreferences>()
    private val displayDensity = activity.resources.displayMetrics.density
    private val fastFlingVelocityThresholdPx = (displayDensity * 48f).toInt().coerceAtLeast(96)

    @Volatile
    var isFastFlinging: Boolean = false
        private set

    val fastFlingFlow = MutableStateFlow(false)

    private fun setFastFlinging(active: Boolean) {
        if (isFastFlinging == active) return
        isFastFlinging = active
        fastFlingFlow.value = active
        if (!active) {
            for (i in 0 until recycler.childCount) {
                val child = recycler.getChildAt(i)
                val holder = recycler.getChildViewHolder(child) as? WebtoonPageHolder
                holder?.onFastFlingEnded()
            }
        }
    }

    /**
     * Recycler view used by this viewer.
     */
    val recycler = WebtoonRecyclerView(activity)

    private val autoScrollController = AutoScrollController(
        scope = scope,
        frameClock = ChoreographerAutoScrollFrameClock(),
        speedPixelsPerSecond = {
            readerPreferences.autoScrollSpeed.get()
                .coerceIn(
                    ReaderPreferences.AUTO_SCROLL_SPEED_MIN,
                    ReaderPreferences.AUTO_SCROLL_SPEED_MAX,
                ) * displayDensity
        },
        canScrollForward = { recycler.canScrollVertically(1) },
        scrollBy = { pixels -> recycler.scrollBy(0, pixels) },
        onEndReached = activity::showMenu,
    )

    val autoScrollEnabled: StateFlow<Boolean> = autoScrollController.enabled

    /**
     * Frame containing the recycler view.
     */
    private val frame = WebtoonFrame(activity)

    /**
     * Distance to scroll when the user taps on one side of the recycler view.
     */
    private val scrollDistance = activity.resources.displayMetrics.heightPixels * 3 / 4

    /**
     * Layout manager of the recycler view.
     */
    private val layoutManager = WebtoonLayoutManager(activity, scrollDistance)

    /**
     * Configuration used by this viewer, like allow taps, or crop image borders.
     */
    val config = WebtoonConfig(scope)

    /**
     * Adapter of the recycler view.
     */
    private val adapter = WebtoonAdapter(this)

    /**
     * Currently active item. It can be a chapter page or a chapter transition.
     */
    private var currentPage: Any? = null
    private var lastCompletedChapterId: Long? = null

    private val threshold: Int = readerPreferences.readerHideThreshold.get().threshold

    init {
        recycler.sidePaddingPercent = config.sidePadding
        recycler.setItemViewCacheSize(RECYCLER_VIEW_CACHE_SIZE)
        recycler.isVisible = false // Don't let the recycler layout yet
        recycler.layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        recycler.isFocusable = false
        recycler.itemAnimator = null
        recycler.layoutManager = layoutManager
        recycler.adapter = adapter
        recycler.addOnScrollListener(
            object : RecyclerView.OnScrollListener() {
                override fun onScrollStateChanged(recyclerView: RecyclerView, newState: Int) {
                    activity.viewModel.setReaderScrolling(newState != RecyclerView.SCROLL_STATE_IDLE)
                    if (newState == RecyclerView.SCROLL_STATE_IDLE || newState == RecyclerView.SCROLL_STATE_DRAGGING) {
                        setFastFlinging(false)
                    }
                }

                override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                    if (recyclerView.scrollState == RecyclerView.SCROLL_STATE_SETTLING) {
                        val absDy = abs(dy)
                        if (absDy >= fastFlingVelocityThresholdPx) {
                            setFastFlinging(true)
                        } else if (absDy < fastFlingVelocityThresholdPx / 2) {
                            setFastFlinging(false)
                        }
                    }
                    onScrolled()

                    if ((dy > threshold || dy < -threshold) && activity.viewModel.state.value.menuVisible) {
                        activity.hideMenu()
                    }

                    if (dy < 0) {
                        val firstIndex = layoutManager.findFirstVisibleItemPosition()
                        val firstItem = adapter.items.getOrNull(firstIndex)
                        if (firstItem is ChapterTransition.Prev && firstItem.to != null) {
                            activity.requestPreloadChapter(firstItem.to)
                        }
                    }

                    val lastIndex = layoutManager.findLastEndVisibleItemPosition()
                    val lastItem = adapter.items.getOrNull(lastIndex)
                    if (lastItem is ChapterTransition.Next && lastItem.to == null) {
                        activity.showMenu()
                    }
                }
            },
        )
        recycler.tapListener = { event ->
            val viewPosition = IntArray(2)
            recycler.getLocationOnScreen(viewPosition)
            val viewPositionRelativeToWindow = IntArray(2)
            recycler.getLocationInWindow(viewPositionRelativeToWindow)
            val pos = PointF(
                (event.rawX - viewPosition[0] + viewPositionRelativeToWindow[0]) / recycler.width,
                (event.rawY - viewPosition[1] + viewPositionRelativeToWindow[1]) / recycler.originalHeight,
            )
            when (config.navigator.getAction(pos)) {
                NavigationRegion.MENU -> activity.toggleMenu()
                NavigationRegion.NEXT, NavigationRegion.RIGHT -> scrollDown()
                NavigationRegion.PREV, NavigationRegion.LEFT -> scrollUp()
            }
        }
        recycler.longTapListener = f@{ event ->
            val child = recycler.findChildViewUnder(event.x, event.y)
            if (child != null) {
                val position = recycler.getChildAdapterPosition(child)
                val item = adapter.items.getOrNull(position)
                if (item is ReaderPage) {
                    val holder = recycler.getChildViewHolder(child) as? WebtoonPageHolder
                    val relX = event.x - child.left
                    val relY = event.y - child.top
                    if (holder?.openTranslationBlockEditorAt(relX, relY) == true) {
                        return@f true
                    }
                    if (activity.viewModel.state.value.menuVisible || config.longTapEnabled) {
                        val translationPosition = holder?.manualTranslationPosition(
                            viewX = relX,
                            viewY = relY,
                        )
                        activity.onPageLongTap(item, translationPosition)
                        return@f true
                    }
                }
            }
            false
        }

        config.imagePropertyChangedListener = {
            recycler.sidePaddingPercent = config.sidePadding
            preserveScrollAnchor {
                refreshAdapter()
            }
        }

        config.sidePaddingChangedListener = {
            preserveScrollAnchor {
                recycler.sidePaddingPercent = config.sidePadding
                var anyChanged = false
                for (i in 0 until recycler.childCount) {
                    val child = recycler.getChildAt(i) ?: continue
                    if ((recycler.getChildViewHolder(child) as? WebtoonPageHolder)?.refreshHorizontalMargins() == true) {
                        anyChanged = true
                    }
                }
                if (anyChanged) {
                    recycler.requestLayout()
                }
            }
        }

        config.themeChangedListener = {
            ActivityCompat.recreate(activity)
        }

        config.doubleTapZoomChangedListener = {
            frame.doubleTapZoom = it
        }

        config.zoomPropertyChangedListener = {
            frame.zoomOutDisabled = it
        }

        config.navigationModeChangedListener = {
            val showOnStart = config.navigationOverlayOnStart || config.forceNavigationOverlay
            activity.binding.navigationOverlay.setNavigation(config.navigator, showOnStart)
        }

        frame.onUserInteraction = ::pauseAutoScroll
        frame.layoutParams = ViewGroup.LayoutParams(MATCH_PARENT, MATCH_PARENT)
        frame.addView(recycler)
    }

    private fun checkAllowPreload(page: ReaderPage?): Boolean {
        // Page is transition page - preload allowed
        page ?: return true

        // Initial opening - preload allowed
        currentPage ?: return true

        val nextItem = adapter.items.getOrNull(adapter.items.size - 1)
        val nextChapter = (nextItem as? ChapterTransition.Next)?.to ?: (nextItem as? ReaderPage)?.chapter

        // Allow preload for
        // 1. Going between pages of same chapter
        // 2. Next chapter page
        return when (page.chapter) {
            (currentPage as? ReaderPage)?.chapter -> true
            nextChapter -> true
            else -> false
        }
    }

    /**
     * Returns the view this viewer uses.
     */
    override fun getView(): View {
        return frame
    }

    /**
     * Destroys this viewer. Called when leaving the reader or swapping viewers.
     */
    override fun destroy() {
        super.destroy()
        autoScrollController.destroy()
        scope.cancel()
    }

    fun toggleAutoScroll() {
        val wasEnabled = autoScrollEnabled.value
        autoScrollController.toggle()
        if (!wasEnabled) activity.hideMenu()
    }

    fun pauseAutoScroll() {
        autoScrollController.pause()
    }

    /**
     * Called from the RecyclerView listener when a [page] is marked as active. It notifies the
     * activity of the change and requests the preload of the next chapter if this is the last page.
     */
    private fun onPageSelected(page: ReaderPage, allowPreload: Boolean) {
        val pages = page.chapter.pages ?: return
        logcat { "onPageSelected: ${page.number}/${pages.size}" }
        activity.onPageSelected(page)

        // Preload next chapter once we're within the last 8 pages of the current chapter
        val inPreloadRange = pages.size - page.number < 8
        if (inPreloadRange && allowPreload && page.chapter == adapter.currentChapter) {
            logcat { "Request preload next chapter because we're at page ${page.number} of ${pages.size}" }
            val nextItem = adapter.items.getOrNull(adapter.items.size - 1)
            val transitionChapter = (nextItem as? ChapterTransition.Next)?.to ?: (nextItem as? ReaderPage)?.chapter
            if (transitionChapter != null) {
                logcat { "Requesting to preload chapter ${transitionChapter.chapter.chapter_number}" }
                activity.requestPreloadChapter(transitionChapter)
            }
        }
    }

    /**
     * Called from the RecyclerView listener when a [transition] is marked as active. It request the
     * preload of the destination chapter of the transition.
     */
    private fun onTransitionSelected(transition: ChapterTransition) {
        logcat { "onTransitionSelected: $transition" }
        // If user scrolled forward past the end of the current chapter into ChapterTransition.Next,
        // ensure the previous chapter's completion is persisted even if fast scroll skipped its last page.
        if (transition is ChapterTransition.Next) {
            activity.viewModel.markChapterCompletedOnForwardTransition(transition.from)
        }
        val toChapter = transition.to
        if (toChapter != null) {
            logcat { "Request preload destination chapter because we're on the transition" }
            activity.requestPreloadChapter(toChapter)
        }
    }

    /**
     * Tells this viewer to set the given [chapters] as active.
     */
    override fun setChapters(chapters: ViewerChapters) {
        val forceTransition = config.alwaysShowChapterTransition || currentPage is ChapterTransition
        adapter.setChapters(chapters, forceTransition)

        if (recycler.isGone) {
            logcat { "Recycler first layout" }
            val pages = chapters.currChapter.pages ?: return
            moveToPage(pages[min(chapters.currChapter.requestedPage, pages.lastIndex)])
            recycler.isVisible = true
        }
    }

    /**
     * Tells this viewer to move to the given [page].
     */
    override fun moveToPage(page: ReaderPage) {
        val position = adapter.items.indexOf(page)
        if (position != -1) {
            layoutManager.scrollToPositionWithOffset(position, 0)
            if (layoutManager.findLastEndVisibleItemPosition() == -1) {
                onScrolled(pos = position)
            }
        } else {
            logcat { "Page $page not found in adapter" }
        }
    }

    fun onScrolled(pos: Int? = null) {
        val position = pos ?: layoutManager.findLastEndVisibleItemPosition()
        val item = adapter.items.getOrNull(position)
        val allowPreload = checkAllowPreload(item as? ReaderPage)
        if (item != null && currentPage != item) {
            val prevPage = currentPage
            currentPage = item
            when (item) {
                is ReaderPage -> {
                    // When fast-scrolling jumps directly from chapter A into chapter B without hitting A's last page,
                    // finalize chapter A (never touching preloaded chapter B!).
                    if (prevPage is ReaderPage && prevPage.chapter != item.chapter) {
                        val prevIdx = adapter.items.indexOf(prevPage)
                        if (prevIdx >= 0 && position > prevIdx) {
                            activity.viewModel.markChapterCompletedOnForwardTransition(prevPage.chapter)
                        }
                    }
                    onPageSelected(item, allowPreload)
                }
                is ChapterTransition -> onTransitionSelected(item)
            }
        }
        // Also cover very short final page when scroll container reaches the absolute bottom.
        if (!recycler.canScrollVertically(1) && item is ReaderPage) {
            val pages = item.chapter.pages
            val chapterId = item.chapter.chapter.id
            if (!pages.isNullOrEmpty() && item.index == pages.lastIndex && lastCompletedChapterId != chapterId) {
                lastCompletedChapterId = chapterId
                activity.viewModel.markChapterCompletedOnForwardTransition(item.chapter)
            }
        }
    }

    /**
     * Scrolls up by [scrollDistance].
     */
    private fun scrollUp() {
        if (config.usePageTransitions) {
            recycler.smoothScrollBy(0, -scrollDistance)
        } else {
            recycler.scrollBy(0, -scrollDistance)
        }
    }

    /**
     * Scrolls down by [scrollDistance].
     */
    private fun scrollDown() {
        if (config.usePageTransitions) {
            recycler.smoothScrollBy(0, scrollDistance)
        } else {
            recycler.scrollBy(0, scrollDistance)
        }
    }

    /**
     * Called from the containing activity when a key [event] is received. It should return true
     * if the event was handled, false otherwise.
     */
    override fun handleKeyEvent(event: KeyEvent): Boolean {
        val isUp = event.action == KeyEvent.ACTION_UP

        when (event.keyCode) {
            KeyEvent.KEYCODE_VOLUME_DOWN -> {
                if (!config.volumeKeysEnabled || activity.viewModel.state.value.menuVisible) {
                    return false
                } else if (isUp) {
                    if (!config.volumeKeysInverted) scrollDown() else scrollUp()
                }
            }
            KeyEvent.KEYCODE_VOLUME_UP -> {
                if (!config.volumeKeysEnabled || activity.viewModel.state.value.menuVisible) {
                    return false
                } else if (isUp) {
                    if (!config.volumeKeysInverted) scrollUp() else scrollDown()
                }
            }
            KeyEvent.KEYCODE_MENU -> if (isUp) activity.toggleMenu()

            KeyEvent.KEYCODE_DPAD_LEFT,
            KeyEvent.KEYCODE_DPAD_UP,
            KeyEvent.KEYCODE_PAGE_UP,
            -> if (isUp) scrollUp()

            KeyEvent.KEYCODE_DPAD_RIGHT,
            KeyEvent.KEYCODE_DPAD_DOWN,
            KeyEvent.KEYCODE_PAGE_DOWN,
            -> if (isUp) scrollDown()
            else -> return false
        }
        return true
    }

    /**
     * Called from the containing activity when a generic motion [event] is received. It should
     * return true if the event was handled, false otherwise.
     */
    override fun handleGenericMotionEvent(event: MotionEvent): Boolean {
        return false
    }

    /**
     * Preserves the reader's proportional scroll position inside the top visible item across
     * width (`sidePadding`) and height (`cropBorders`, `dualPageSplit`, `dualPageRotateToFit`)
     * layout changes so resizing never jumps back to page 0.
     */
    private fun preserveScrollAnchor(block: () -> Unit) {
        val anchorPos = layoutManager.findFirstVisibleItemPosition()
        val anchorView = if (anchorPos != RecyclerView.NO_POSITION) {
            layoutManager.findViewByPosition(anchorPos)
        } else {
            null
        }
        val oldTop = anchorView?.top ?: 0
        val oldHeight = anchorView?.height?.takeIf { it > 0 } ?: 1
        val scrolledFraction = (-oldTop).coerceAtLeast(0).toFloat() / oldHeight.toFloat()

        block()

        if (anchorPos != RecyclerView.NO_POSITION) {
            recycler.post {
                val newView = layoutManager.findViewByPosition(anchorPos)
                val targetHeight = newView?.height?.takeIf { it > 0 } ?: oldHeight
                val targetOffset = -(scrolledFraction * targetHeight).roundToInt()
                layoutManager.scrollToPositionWithOffset(anchorPos, targetOffset)
            }
        }
    }

    /**
     * Notifies adapter of changes around the current page to trigger a relayout in the recycler.
     * Used when an image configuration is changed.
     */
    private fun refreshAdapter() {
        val position = layoutManager.findLastEndVisibleItemPosition()
        adapter.refresh()
        val start = max(0, position - 3)
        val end = min(position + 3, adapter.itemCount - 1)
        if (adapter.itemCount > 0 && end >= start) {
            adapter.notifyItemRangeChanged(start, (end - start + 1).coerceAtLeast(1))
        }
    }

    override fun refreshTranslations(page: ReaderPage, forceOverlay: Boolean) {
        val position = adapter.items.indexOfFirst { it === page }
        if (position < 0) return
        val holder = recycler.findViewHolderForAdapterPosition(position) as? WebtoonPageHolder
        if (holder != null) {
            holder.refreshTranslationOverlay(forceOverlay)
        } else if (recycler.isComputingLayout) {
            recycler.post {
                val recheck = recycler.findViewHolderForAdapterPosition(position) as? WebtoonPageHolder
                recheck?.refreshTranslationOverlay(forceOverlay)
            }
        }
        // Off-screen pages read page.preparedLiveOverlay directly on bind(); avoid wasteful notifyItemChanged rebinds.
    }
}

// Double the cache size to reduce rebinds/recycles incurred by the extra layout space on scroll direction changes
private const val RECYCLER_VIEW_CACHE_SIZE = 4
