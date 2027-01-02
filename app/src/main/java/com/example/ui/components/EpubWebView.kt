package com.example.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.net.Uri
import android.os.Build
import android.util.Log
import android.view.ActionMode
import android.view.MotionEvent
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDownward
import androidx.compose.material.icons.filled.ArrowUpward
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.example.R
import com.example.data.db.BookmarkEntity
import com.example.data.prefs.ReaderFontFamily
import com.example.data.prefs.ReaderMode
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.typographyDiffersFrom
import com.example.data.prefs.ReaderAutoScrollIntegrator
import androidx.compose.runtime.withFrameNanos
import com.example.data.prefs.ReaderTextAlign
import com.example.epub.EpubParser
import com.example.ui.theme.ReaderThemeMode
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayInputStream
import java.io.File
import java.io.FileInputStream
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Locale
import java.util.zip.ZipFile
import kotlin.math.abs
import kotlin.math.pow

enum class ChapterPullDirection {
    NONE,
    PREV,
    NEXT
}

data class TextSelectionRectInfo(
    val text: String = "",
    val sentenceIndex: Int = -1,
    /** Character offsets of the selection inside its sentence span; -1 when unknown. */
    val startOffset: Int = -1,
    val endOffset: Int = -1,
    /** Occurrences of the selected text before it in this chapter, for anchoring. */
    val occurrenceIndex: Int = 0,
    val paragraphText:String = "",
    val paragraphStart:Int = -1,
    val paragraphEnd:Int = -1,
    val topCssPx: Float = 0f,
    val bottomCssPx: Float = 0f,
    val leftCssPx: Float = 0f,
    val rightCssPx: Float = 0f,
    val viewportWidthCssPx: Float = 1f,
    val viewportHeightCssPx: Float = 1f
)

private class EpubZipHolder(
    private val zip: ZipFile,
    private val tempFile: File?
) {
    private val lock = Any()

    @Volatile
    private var closed = false

    fun readResource(url: String): EpubParser.ZipResourceData? {
        synchronized(lock) {
            if (closed) return null
            return runCatching { EpubParser.readZipResource(zip, url) }.getOrNull()
        }
    }

    fun close() {
        synchronized(lock) {
            if (closed) return
            closed = true
            runCatching { zip.close() }
            runCatching { tempFile?.delete() }
        }
    }
}

internal data class LogicalScrollState(
    val logicalPos: Int,
    val logicalMax: Int,
    val ratio: Float,
    val page: Int,
    val total: Int,
    val axis: String,
    val originMode: String
)

private class LexiBookWebView(context: Context) : WebView(context) {
    var isDestroyedOrDead: Boolean = false
    var chapterLoadToken = 0L
    var initializedChapterToken = 0L
    var appliedReaderSettings: ReaderSettings? = null
    var appliedForceScroll = false
    var isPagedMode: Boolean = false
    var isLogicalScrollerX: Boolean = false
    var logicalAxis: ReaderDocumentAxis = ReaderDocumentAxis.HORIZONTAL_LTR
    var lastNaturalAxis: ReaderDocumentAxis = ReaderDocumentAxis.HORIZONTAL_LTR
    var lastHorizontalOverrideActive: Boolean = false
    var lastIsFixedLayout: Boolean = false
    var logicalScrollState: LogicalScrollState? = null
    var pendingAxisState: ReaderAxisState? = null
    var pendingLogicalState: LogicalScrollState? = null
    var hasPrevChapter: Boolean = false
    var hasNextChapter: Boolean = false
    var onPullStateChanged: ((ChapterPullDirection, Float) -> Unit)? = null
    var onPullTriggered: ((ChapterPullDirection) -> Unit)? = null
    var onScrollPositionChanged: ((Int) -> Unit)? = null
    /** The same position as a 0..1 fraction of the chapter, for the mode switch. */
    var onScrollFractionChanged: ((Float) -> Unit)? = null
    /** Fired once per gesture when the reader drags the page, so follow can yield (15.2). */
    var onScreenfulsChanged: ((Int,Int) -> Unit)? = null
        set(value) {
            field = value
            lastScreenfuls = null
        }
    private var lastScreenfuls: Pair<Int,Int>? = null
    private var lastScreenfulsToken = 0L

    override fun onDraw(canvas: android.graphics.Canvas) {
        super.onDraw(canvas)
        val callback = onScreenfulsChanged ?: return
        val token = chapterLoadToken
        if (isPagedMode || isLogicalScrollerX || token == 0L || token != initializedChapterToken || isDestroyedOrDead) return
        val measured = com.example.data.prefs.readerScreenfuls(
            scrollY, computeVerticalScrollExtent(), computeVerticalScrollRange()) ?: return
        if (lastScreenfulsToken == token && measured == lastScreenfuls) return
        lastScreenfuls = measured
        lastScreenfulsToken = token
        post {
            if (!isDestroyedOrDead && chapterLoadToken == token && initializedChapterToken == token &&
                onScreenfulsChanged === callback) callback(measured.first, measured.second)
        }
    }
    var onUserScrollStarted: (() -> Unit)? = null
    var onAutoScrollTouch: (() -> Unit)? = null
    var gestureControls: ReaderGestureControls? = null
    private val readerGestureHandler = ReaderGestureHandler()
    private var userScrollReported = false
    var onFlipPageRequested: ((Int) -> Unit)? = null
    var onCenterTapped: (() -> Unit)? = null

    private var touchStartX = 0f
    private var touchStartY = 0f
    private var isHorizontalSwipe = false
    private var activePull = ChapterPullDirection.NONE
    private var currentProgress = 0f
    private var pullStartRawY = 0f
    private var startedAtTop = false
    private var startedAtBottom = false
    private var lastDragRawY = 0f
    private val verticalEdgePull = VerticalEdgePullController()
    private val touchSlop by lazy { ViewConfiguration.get(context).scaledTouchSlop.toFloat() }
    private val swipeThresholdPx by lazy { 42f * resources.displayMetrics.density }
    private val triggerThresholdPx by lazy { 150f * resources.displayMetrics.density }
    private val horizontalPullThresholdPx by lazy { 84f * resources.displayMetrics.density }
    internal val flowCompatResizeRunnable = Runnable {
        if (!isPagedMode && !isDestroyedOrDead && isAttachedToWindow &&
            chapterLoadToken != 0L && chapterLoadToken == initializedChapterToken
        ) {
            evaluateJavascript(
                "window.LexiCompat && window.LexiCompat.apply(window.__lexiCompatConfig);",
                null
            )
        }
    }

    var activeActionMode: ActionMode? = null
        private set
    var hasActiveJsSelection: Boolean = false

    fun finishActiveActionMode() {
        activeActionMode?.finish()
        activeActionMode = null
        hasActiveJsSelection = false
    }

    private fun wrapActionModeCallback(delegate: ActionMode.Callback?): ActionMode.Callback2 {
        return object : ActionMode.Callback2() {
            override fun onCreateActionMode(mode: ActionMode, menu: android.view.Menu): Boolean {
                val keep = delegate?.onCreateActionMode(mode, menu) ?: true
                menu.clear()
                if (keep) {
                    activeActionMode = mode
                }
                return keep
            }

            override fun onPrepareActionMode(mode: ActionMode, menu: android.view.Menu): Boolean {
                delegate?.onPrepareActionMode(mode, menu)
                menu.clear()
                return true
            }

            override fun onActionItemClicked(mode: ActionMode, item: android.view.MenuItem): Boolean {
                return delegate?.onActionItemClicked(mode, item) ?: false
            }

            override fun onDestroyActionMode(mode: ActionMode) {
                if (activeActionMode === mode) {
                    activeActionMode = null
                }
                delegate?.onDestroyActionMode(mode)
            }

            override fun onGetContentRect(mode: ActionMode, view: android.view.View, outRect: android.graphics.Rect) {
                // Keep system FloatingToolbar positioned off-screen and empty so only Compose Selection Pill is shown
                outRect.set(-10000, -10000, -9999, -9999)
            }
        }
    }

    override fun startActionMode(callback: ActionMode.Callback?): ActionMode? {
        return super.startActionMode(wrapActionModeCallback(callback))
    }

    override fun startActionMode(callback: ActionMode.Callback?, type: Int): ActionMode? {
        return super.startActionMode(wrapActionModeCallback(callback), type)
    }

    override fun onScrollChanged(l: Int, t: Int, oldl: Int, oldt: Int) {
        super.onScrollChanged(l, t, oldl, oldt)
        if (!isPagedMode && !isLogicalScrollerX && chapterLoadToken == initializedChapterToken && abs(t - oldt) > 24) {
            onScrollPositionChanged?.invoke(t)
            // Same position, expressed as a share of what can actually scroll. Read from the
            // view rather than from the page, so it needs no JS round trip.
            val scrollable = (computeVerticalScrollRange() - computeVerticalScrollExtent()).coerceAtLeast(0)
            onScrollFractionChanged?.invoke(
                if (scrollable > 0) (t.toFloat() / scrollable).coerceIn(0f, 1f) else 0f
            )
        }
    }

    fun currentScrollFraction(): Float {
        val available = (computeVerticalScrollRange() - computeVerticalScrollExtent()).coerceAtLeast(0)
        return if (available > 0) (scrollY.toFloat() / available).coerceIn(0f, 1f) else 0f
    }

    /**
     * Bring [sentenceIndex] to [anchorFraction] of the viewport, 0.4 = 40% from the top.
     * Additive (§11.1 named change, Phase 15.2): it reads the span's rect and scrolls. It
     * does not touch pagination, the highlight spans or the chapter bookkeeping, and it is
     * a no-op when the span is missing — which is what happens between a load and its paint.
     */
    fun scrollToSentence(sentenceIndex: Int, anchorFraction: Float = 0.4f) {
        if (sentenceIndex < 0 || isDestroyedOrDead) return
        val fraction = anchorFraction.coerceIn(0f, 1f)
        evaluateJavascript(
            "(function(){" +
                "var vc=window.LexiCompat&&window.LexiCompat.vertical;" +
                "if(vc&&vc.isActive()){vc.revealSentence($sentenceIndex,'smooth');return;}" +
                "var el=document.querySelector('.lexi-s[data-idx=\"$sentenceIndex\"]');" +
                "if(!el)return;" +
                "var r=el.getBoundingClientRect();" +
                "var t=window.pageYOffset+r.top-(window.innerHeight*$fraction)+(r.height/2);" +
                "if(t<0)t=0;" +
                "window.scrollTo({top:t,behavior:'smooth'});" +
                "})();",
            null
        )
    }

    /**
     * Focus mode (Phase 15.2): the spoken sentence's paragraph stays at full opacity and
     * everything else dims to 0.45. The dimming is applied to the `.lexi-s` spans, not to
     * block elements — nested blocks would compound the opacity — and no font size or line
     * height is touched, because that reflows the page and is what makes a reader jump.
     */
    fun setSentenceFocus(enabled: Boolean, sentenceIndex: Int) {
        if (isDestroyedOrDead) return
        evaluateJavascript(
            "(function(){" +
                "var st=document.getElementById('lexi-focus-style');" +
                "if(!st){st=document.createElement('style');st.id='lexi-focus-style';" +
                "st.textContent='body.lexi-focus-on .lexi-s{opacity:.45;transition:opacity .18s ease}'+" +
                "'body.lexi-focus-on .lexi-focus-block .lexi-s{opacity:1}';" +
                "(document.head||document.documentElement).appendChild(st);}" +
                "var prev=document.querySelectorAll('.lexi-focus-block');" +
                "for(var i=0;i<prev.length;i++){prev[i].classList.remove('lexi-focus-block');}" +
                "if(!$enabled){document.body.classList.remove('lexi-focus-on');return;}" +
                "var el=document.querySelector('.lexi-s[data-idx=\"$sentenceIndex\"]');" +
                "if(el){var b=el.closest('p,h1,h2,h3,h4,h5,h6,li,blockquote,div');" +
                "if(b){b.classList.add('lexi-focus-block');}}" +
                "document.body.classList.add('lexi-focus-on');" +
                "})();",
            null
        )
    }

    private fun pullProgressFor(pullPx: Float): Float {
        val ratio = (pullPx / triggerThresholdPx).coerceIn(0f, 1.3f)
        return ratio.pow(1.35f).coerceIn(0f, 1.3f)
    }

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (!isDestroyedOrDead && isAttachedToWindow && (w != ow || h != oh) && w > 0 && h > 0) {
            if (isPagedMode) {
                post {
                    if (!isDestroyedOrDead && isAttachedToWindow) {
                        evaluateJavascript("window.lexiRecalcPagination && window.lexiRecalcPagination();", null)
                    }
                }
            } else if (chapterLoadToken != 0L && chapterLoadToken == initializedChapterToken) {
                removeCallbacks(flowCompatResizeRunnable)
                postDelayed(flowCompatResizeRunnable, 100L)
            }
        }
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(flowCompatResizeRunnable)
        activeActionMode = null
        super.onDetachedFromWindow()
    }

    private var verticalTouchGeneration = 0L

    private fun clearVerticalPull() {
        verticalTouchGeneration++
        if (verticalEdgePull.reset()) {
            runCatching {
                evaluateJavascript("window.lexiRestoreSelection && window.lexiRestoreSelection();", null)
            }
            onPullStateChanged?.invoke(ChapterPullDirection.NONE, 0f)
        }
    }

    private fun confirmVerticalPull(direction: ChapterPullDirection) {
        val token = chapterLoadToken
        val generation = verticalTouchGeneration
        if (token == 0L || token != initializedChapterToken || isDestroyedOrDead) return
        val delta = if (direction == ChapterPullDirection.PREV) -1 else 1
        // One live boundary check per committed gesture, never per MOVE.
        val js = "!!(window.LexiVerticalScroller && window.LexiVerticalScroller.canCrossBoundary($delta, '$token'))"
        runCatching {
            evaluateJavascript(js) { result ->
                if (result == "true" && generation == verticalTouchGeneration &&
                    token == chapterLoadToken && token == initializedChapterToken &&
                    isLogicalScrollerX && !isDestroyedOrDead &&
                    activeActionMode == null && !hasActiveJsSelection) {
                    onPullTriggered?.invoke(direction)
                }
            }
        }
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_DOWN) clearVerticalPull()

        if (event.actionMasked == MotionEvent.ACTION_DOWN) onAutoScrollTouch?.invoke()
        if (readerGestureHandler.handle(this,event,gestureControls,activeActionMode!=null || hasActiveJsSelection || verticalEdgePull.activePull != ChapterPullDirection.NONE) {
                // The original scroll gesture must receive CANCEL before a new
                // edge/pinch gesture takes ownership of the same pointer stream.
                val cancel = MotionEvent.obtain(event).apply { action=MotionEvent.ACTION_CANCEL }
                super.onTouchEvent(cancel)
                cancel.recycle()
                isHorizontalSwipe=false
                activePull=ChapterPullDirection.NONE
                currentProgress=0f
                clearVerticalPull()
                onPullStateChanged?.invoke(ChapterPullDirection.NONE,0f)
            }) return true
        // When text selection or handles are active, never intercept drags/swipes so handles track smoothly
        if (activeActionMode != null || hasActiveJsSelection) {
            isHorizontalSwipe = false
            activePull = ChapterPullDirection.NONE
            currentProgress = 0f
            clearVerticalPull()
            onPullStateChanged?.invoke(ChapterPullDirection.NONE, 0f)
            return super.onTouchEvent(event)
        }

        if (isLogicalScrollerX && event.pointerCount != 1) {
            clearVerticalPull()
            activePull = ChapterPullDirection.NONE
            currentProgress = 0f
            return super.onTouchEvent(event)
        }

        if (isPagedMode && !isLogicalScrollerX) {
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchStartX = event.x
                    touchStartY = event.rawY
                    isHorizontalSwipe = false
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - touchStartX
                    val dy = event.rawY - touchStartY
                    if (!isHorizontalSwipe && abs(dx) > touchSlop && abs(dx) > abs(dy) * 1.15f) {
                        isHorizontalSwipe = true
                        val cancelEvent = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        super.onTouchEvent(cancelEvent)
                        cancelEvent.recycle()
                    }
                    if (isHorizontalSwipe || abs(dy) > touchSlop) {
                        return true
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (isHorizontalSwipe) {
                        val dx = event.x - touchStartX
                        isHorizontalSwipe = false
                        if (dx < -swipeThresholdPx) {
                            onFlipPageRequested?.invoke(1)
                        } else if (dx > swipeThresholdPx) {
                            onFlipPageRequested?.invoke(-1)
                        }
                        return true
                    }
                }
                MotionEvent.ACTION_CANCEL -> {
                    isHorizontalSwipe = false
                }
            }
            return super.onTouchEvent(event)
        }

        if (isLogicalScrollerX) {
            // Vertical-axis chapters scroll natively along X. Support horizontal edge
            // overscroll pull-to-chapter respecting writing progression (vertical-rl vs vertical-lr).
            val state = logicalScrollState
            val (atStart, atEnd) = verticalPullEdges(state?.logicalPos, state?.logicalMax)
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    touchStartX = event.x
                    touchStartY = event.rawY
                    userScrollReported = false
                    activePull = ChapterPullDirection.NONE
                    currentProgress = 0f
                    verticalEdgePull.onDown(event.rawX, event.rawY, atStart, atEnd)
                }
                MotionEvent.ACTION_MOVE -> {
                    val dx = event.x - touchStartX
                    val dy = event.rawY - touchStartY
                    if (!userScrollReported && abs(dx) > touchSlop && abs(dx) > abs(dy)) {
                        userScrollReported = true
                        onUserScrollStarted?.invoke()
                    }
                    val pull = verticalEdgePull.onMove(
                        rawX = event.rawX,
                        rawY = event.rawY,
                        axis = logicalAxis,
                        atStart = atStart,
                        atEnd = atEnd,
                        hasPrevChapter = hasPrevChapter,
                        triggerThresholdPx = horizontalPullThresholdPx,
                        armSlopPx = touchSlop.coerceAtLeast(1f)
                    )
                    if (pull.armedNow) {
                        val cancelEvent = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        super.onTouchEvent(cancelEvent)
                        cancelEvent.recycle()
                        runCatching {
                            evaluateJavascript("window.lexiSuppressSelection && window.lexiSuppressSelection();", null)
                        }
                    }
                    if (pull.stateChanged) {
                        activePull = pull.activeDirection
                        currentProgress = pull.progress
                        onPullStateChanged?.invoke(pull.activeDirection, pull.progress)
                    }
                    if (pull.consume) return true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    val pull = verticalEdgePull.onUpOrCancel(event.actionMasked == MotionEvent.ACTION_UP, event.rawX)
                    activePull = ChapterPullDirection.NONE
                    currentProgress = 0f
                    if (pull.stateChanged || pull.triggered != ChapterPullDirection.NONE) {
                        runCatching {
                            evaluateJavascript("window.lexiRestoreSelection && window.lexiRestoreSelection();", null)
                        }
                        onPullStateChanged?.invoke(ChapterPullDirection.NONE, 0f)
                    }
                    if (pull.triggered != ChapterPullDirection.NONE) {
                        confirmVerticalPull(pull.triggered)
                        return true
                    }
                    if (pull.consume) return true
                }
            }
            return super.onTouchEvent(event)
        }

        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN -> {
                touchStartX = event.x
                touchStartY = event.rawY
                lastDragRawY = event.rawY
                val maxScrollY = (computeVerticalScrollRange() - computeVerticalScrollExtent()).coerceAtLeast(0)
                startedAtTop = scrollY <= 3
                startedAtBottom = maxScrollY <= 8 || scrollY >= (maxScrollY - 4).coerceAtLeast(0)
                activePull = ChapterPullDirection.NONE
                currentProgress = 0f
                userScrollReported = false
            }
            MotionEvent.ACTION_MOVE -> {
                val dx = event.x - touchStartX
                val dy = event.rawY - touchStartY
                // A drag, not a tap: the reader is taking the page, so follow yields once
                // per gesture (Phase 15.2).
                if (!userScrollReported && abs(dy) > touchSlop && abs(dy) > abs(dx)) {
                    userScrollReported = true
                    onUserScrollStarted?.invoke()
                }
                val maxScrollY = (computeVerticalScrollRange() - computeVerticalScrollExtent()).coerceAtLeast(0)
                // A view that reports no scrollable range made atBottom true at the top of every
                // chapter, so the first upward drag armed a chapter pull instead of scrolling.
                val canScroll = maxScrollY > 8
                val atTop = scrollY <= 3
                // A page shorter than the screen has nothing below it: it *is* at its bottom, so a
                // pull there must turn the chapter. Only a page that can scroll has to reach the
                // end first. (Requiring canScroll here left short pages with no way to advance.)
                val atBottom = !canScroll || scrollY >= (maxScrollY - 4).coerceAtLeast(0)

                if (activePull == ChapterPullDirection.NONE) {
                    if (isVerticalPullGesture(dx, dy)) {
                        if (atBottom && dy < -24f) {
                            activePull = ChapterPullDirection.NEXT
                        } else if (atTop && dy > 24f && hasPrevChapter) {
                            activePull = ChapterPullDirection.PREV
                        }
                    }
                    if (activePull != ChapterPullDirection.NONE) {
                        // Only distance dragged after reaching the edge counts. Otherwise
                        // a long normal scroll could accidentally commit a chapter change.
                        pullStartRawY = when {
                            activePull == ChapterPullDirection.NEXT && startedAtBottom -> touchStartY - 24f
                            activePull == ChapterPullDirection.PREV && startedAtTop -> touchStartY + 24f
                            else -> lastDragRawY
                        }
                        // Cancel Chromium's drag before moving the paper. Use raw screen
                        // coordinates above so the moving viewport cannot feed back into dy.
                        val cancelEvent = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                        super.onTouchEvent(cancelEvent)
                        cancelEvent.recycle()
                        // A vertical drag over text otherwise starts a selection and
                        // leaves a stray blue span behind.
                        runCatching {
                            evaluateJavascript(
                                "window.lexiSuppressSelection && window.lexiSuppressSelection();",
                                null
                            )
                        }
                    }
                }

                when (activePull) {
                    ChapterPullDirection.NEXT -> {
                        val pullPx = (pullStartRawY - event.rawY).coerceAtLeast(0f)
                        // Resistance: progress trails the finger, so the further you
                        // pull the more it costs. A linear ratio felt weightless.
                        currentProgress = pullProgressFor(pullPx)
                        onPullStateChanged?.invoke(ChapterPullDirection.NEXT, currentProgress)
                        return true
                    }
                    ChapterPullDirection.PREV -> {
                        val pullPx = (event.rawY - pullStartRawY).coerceAtLeast(0f)
                        currentProgress = pullProgressFor(pullPx)
                        onPullStateChanged?.invoke(ChapterPullDirection.PREV, currentProgress)
                        return true
                    }
                    ChapterPullDirection.NONE -> lastDragRawY = event.rawY
                }
            }
            MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                val hadPull = activePull != ChapterPullDirection.NONE
                val firedDir = if (event.actionMasked == MotionEvent.ACTION_UP && currentProgress >= 1.0f) {
                    activePull
                } else {
                    ChapterPullDirection.NONE
                }
                activePull = ChapterPullDirection.NONE
                currentProgress = 0f
                runCatching {
                    evaluateJavascript(
                        "window.lexiRestoreSelection && window.lexiRestoreSelection();",
                        null
                    )
                }
                onPullStateChanged?.invoke(ChapterPullDirection.NONE, 0f)
                if (firedDir != ChapterPullDirection.NONE) {
                    onPullTriggered?.invoke(firedDir)
                    return true
                }
                if (hadPull) return true
            }
        }
        return super.onTouchEvent(event)
    }
}
private fun destroyWebViewSafely(wv: LexiBookWebView) {
    wv.onPullStateChanged = null
    wv.onPullTriggered = null
    wv.onScrollPositionChanged = null
    wv.onScrollFractionChanged = null
    wv.onFlipPageRequested = null
    wv.onCenterTapped = null
    wv.onUserScrollStarted = null
    wv.onAutoScrollTouch = null
    wv.gestureControls = null
    if (wv.isDestroyedOrDead) {
        runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
        return
    }
    wv.removeCallbacks(wv.flowCompatResizeRunnable)
    wv.isDestroyedOrDead = true
    runCatching { wv.finishActiveActionMode() }
    // Never clear the ViewRoot handler: the incoming renderer and the host
    // can be sharing it. Every deferred callback is identity/token fenced.
    runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
    runCatching { wv.stopLoading() }
    runCatching { wv.onPause() }
    runCatching { wv.removeJavascriptInterface("LexiBridge") }
    runCatching { wv.webViewClient = WebViewClient() }
    runCatching { wv.webChromeClient = null }
    runCatching { wv.clearHistory() }
    runCatching { wv.removeAllViews() }
    runCatching { wv.destroy() }
}

/**
 * Gatekeeper for every URL that leaves the reader.
 *
 * EPUB content is untrusted input: the format permits scripted XHTML, so a
 * crafted or careless book can run JavaScript in the same page as [LexiWebJsBridge]
 * and call [LexiWebJsBridge.onExternalLinkClicked]. Only http and https are
 * allowed through, which rules out intent://, file://, content://, javascript:
 * and arbitrary custom schemes reaching an Intent.ACTION_VIEW.
 */
internal fun isSafeExternalUrl(url: String): Boolean {
    val trimmed = url.trim()
    if (trimmed.isEmpty()) return false
    val scheme = runCatching { Uri.parse(trimmed).scheme }.getOrNull()
        ?.lowercase(Locale.ROOT) ?: return false
    return scheme == "http" || scheme == "https"
}

private class LexiWebJsBridge(
    private val isAliveProvider: () -> Boolean,
    private val enableSentenceTapProvider: () -> Boolean,
    private val onSentenceTappedCallback: (Int) -> Unit,
    private val onTextSelectedCallback: (TextSelectionRectInfo) -> Unit,
    private val onPageStateChangedCallback: (Int, Int) -> Unit,
    private val onPageBoundaryReachedCallback: (Int) -> Unit,
    private val onCenterTappedCallback: () -> Unit,
    private val onReaderTapZoneCallback: (Int) -> Unit,
    private val onExternalLinkClickedCallback: (String) -> Unit,
    private val onInternalLinkClickedCallback: (String) -> Unit,
    private val onFootnoteLinkClickedCallback: (String) -> Unit,
    private val onFootnoteBacklinkClickedCallback: (String) -> Unit,
    private val onHighlightTappedCallback: (Long) -> Unit,
    private val onRendererAxisChangedCallback: (String, String, Long) -> Unit = { _, _, _ -> },
    private val onChapterAxisInfoCallback: (String, String, Boolean, Boolean, Long) -> Unit = { _, _, _, _, _ -> },
    private val onLogicalScrollChangedCallback: (LogicalScrollState, Long) -> Unit = { _, _ -> }
) {
    @JavascriptInterface
    fun onSentenceTapped(idx: Int) {
        if (!isAliveProvider()) return
        if (enableSentenceTapProvider()) {
            onSentenceTappedCallback(idx)
        } else {
            onCenterTappedCallback()
        }
    }
    @JavascriptInterface
    fun onTextSelected(text: String) {
        if (!isAliveProvider()) return
        val clean = text.trim()
        if (clean.isEmpty()) {
            onTextSelectedCallback(TextSelectionRectInfo())
        } else {
            onTextSelectedCallback(TextSelectionRectInfo(text = clean, sentenceIndex = -1))
        }
    }
    @JavascriptInterface
    fun onTextSelectedWithSentence(text: String, sentenceIndex: Int) {
        if (!isAliveProvider()) return
        val clean = text.trim()
        if (clean.isEmpty()) {
            onTextSelectedCallback(TextSelectionRectInfo())
        } else {
            onTextSelectedCallback(TextSelectionRectInfo(text = clean, sentenceIndex = sentenceIndex))
        }
    }
    @JavascriptInterface
    fun onTextSelectedWithRect(payloadJson: String) {
        if (!isAliveProvider()) return
        val info = runCatching {
            val obj = JSONObject(payloadJson)
            val txt = obj.optString("text", "").trim()
            if (txt.isEmpty()) {
                TextSelectionRectInfo()
            } else {
                TextSelectionRectInfo(
                    text = txt,
                    sentenceIndex = obj.optInt("sentenceIndex", -1),
                    startOffset = obj.optInt("startOffset", -1),
                    endOffset = obj.optInt("endOffset", -1),
                    occurrenceIndex = obj.optInt("occurrenceIndex", 0),
                    paragraphText=obj.optString("paragraphText",""),
                    paragraphStart=obj.optInt("paragraphStart",-1),
                    paragraphEnd=obj.optInt("paragraphEnd",-1),
                    topCssPx = obj.optDouble("top", 0.0).toFloat(),
                    bottomCssPx = obj.optDouble("bottom", 0.0).toFloat(),
                    leftCssPx = obj.optDouble("left", 0.0).toFloat(),
                    rightCssPx = obj.optDouble("right", 0.0).toFloat(),
                    viewportWidthCssPx = obj.optDouble("viewportWidth", 1.0).toFloat().coerceAtLeast(1f),
                    viewportHeightCssPx = obj.optDouble("viewportHeight", 1.0).toFloat().coerceAtLeast(1f)
                )
            }
        }.getOrElse { TextSelectionRectInfo() }
        onTextSelectedCallback(info)
    }
    @JavascriptInterface
    fun onTextSelectionCleared() {
        if (!isAliveProvider()) return
        onTextSelectedCallback(TextSelectionRectInfo())
    }
    @JavascriptInterface
    fun onHighlightTapped(id: String) {
        if (!isAliveProvider()) return
        val parsed = id.trim().toLongOrNull() ?: return
        onHighlightTappedCallback(parsed)
    }
    @JavascriptInterface
    fun onPageStateChanged(currentPage: Int, totalPages: Int) {
        if (!isAliveProvider()) return
        onPageStateChangedCallback(currentPage, totalPages)
    }
    @JavascriptInterface
    fun onPageBoundaryReached(direction: Int) {
        if (!isAliveProvider()) return
        onPageBoundaryReachedCallback(direction)
    }
    @JavascriptInterface
    fun onCenterTapped() {
        if (!isAliveProvider()) return
        onCenterTappedCallback()
    }
    @JavascriptInterface
    fun onReaderTapZone(zone: Int) {
        if (isAliveProvider() && zone in 0..8) onReaderTapZoneCallback(zone)
    }
    @JavascriptInterface
    fun onExternalLinkClicked(url: String) {
        if (!isAliveProvider()) return
        // Reject anything that is not plain web content before it reaches the host.
        if (!isSafeExternalUrl(url)) return
        onExternalLinkClickedCallback(url)
    }
    @JavascriptInterface
    fun onInternalLinkClicked(url: String) {
        if (!isAliveProvider()) return
        onInternalLinkClickedCallback(url)
    }
    @JavascriptInterface
    fun onFootnoteLinkClicked(payloadJson: String) {
        if (!isAliveProvider()) return
        onFootnoteLinkClickedCallback(payloadJson)
    }
    @JavascriptInterface
    fun onFootnoteBacklinkClicked(rawHref: String) {
        if (!isAliveProvider()) return
        onFootnoteBacklinkClickedCallback(rawHref)
    }
    @JavascriptInterface
    fun onRendererAxisChanged(axis: String, renderer: String, documentToken: String) {
        if (!isAliveProvider()) return
        val token = documentToken.toLongOrNull() ?: return
        onRendererAxisChangedCallback(axis, renderer, token)
    }
    @JavascriptInterface
    fun onChapterAxisInfo(
        naturalAxis: String,
        effectiveAxis: String,
        overrideActive: Boolean,
        isFixedLayout: Boolean,
        documentToken: String
    ) {
        if (!isAliveProvider()) return
        val token = documentToken.toLongOrNull() ?: return
        onChapterAxisInfoCallback(naturalAxis, effectiveAxis, overrideActive, isFixedLayout, token)
    }
    @JavascriptInterface
    fun onLogicalScrollChanged(
        logicalPos: Int,
        logicalMax: Int,
        ratio: Double,
        page: Int,
        total: Int,
        axis: String,
        originMode: String,
        documentToken: String
    ) {
        if (!isAliveProvider() || total < 1 || !ratio.isFinite()) return
        val token = documentToken.toLongOrNull() ?: return
        onLogicalScrollChangedCallback(
            LogicalScrollState(
                logicalPos = logicalPos.coerceAtLeast(0),
                logicalMax = logicalMax.coerceAtLeast(0),
                ratio = ratio.toFloat().coerceIn(0f, 1f),
                page = page.coerceIn(0, total - 1),
                total = total,
                axis = axis,
                originMode = originMode
            ),
            token
        )
    }
}
/**
 * This WebView is a scroll renderer, and only that.
 *
 * Paged mode is a separate surface (PagedReader and paged-engine.js), so the legacy
 * pagination that used to hang off `readingMode == PAGED` inside this file — horizontal
 * page stepping in the touch handler, a recalc on size change, and the CSS block — is
 * unreachable. It used to be unreachable because the preference layer forced every
 * install to scroll; now it is unreachable by construction, so a caller that passes
 * Paged settings here cannot wake it up and fight the real engine.
 */
private const val IN_WEBVIEW_PAGING_ENABLED = false

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun EpubWebView(
    fileKey: String,
    isDirectPath: Boolean,
    chapterPayload: EpubParser.WebChapterPayload,
    readerSettings: ReaderSettings,
    activeSentenceIndex: Int,
    hasPrevChapter: Boolean,
    hasNextChapter: Boolean,
    chapterHighlights: List<BookmarkEntity> = emptyList(),
    enableSentenceTap: Boolean = false,
    onSentenceTapped: (Int) -> Unit = {},
    onPullPrevChapter: () -> Unit,
    onPullNextChapter: () -> Unit,
    onEndOfBookReached: () -> Unit = {},
    onPullProgress: (ChapterPullDirection, Float) -> Unit = { _, _ -> },
    anchoredTerms: List<com.example.data.db.PronunciationRuleEntity> = emptyList(),
    onScrollChanged: (Int) -> Unit = {},
    /** Reports the same position as a 0..1 fraction of the chapter, for the mode switch. */
    onScrollFractionChanged: (Float) -> Unit = {},
    /** Scroll to a 0..1 fraction of the chapter; the timestamp restarts the effect. */
    scrollFractionTrigger: Pair<Float, Long>? = null,
    onTextSelectedWithSentence: (String, Int) -> Unit = { _, _ -> },
    onTextSelectedWithRect: (TextSelectionRectInfo) -> Unit = {},
    initialPageOnLoad: Int = 0,
    initialAnchorOnLoad: String? = null,
    /**
     * Scroll offset to restore once, after the first page of this composition has finished
     * loading. Used across a configuration change, where the reader's saved offset is known
     * before the WebView exists (9.3, bug 5). Additive and defaulted: no caller has to pass
     * it, and nothing about parsing or scroll bookkeeping changes.
     */
    initialScrollY: Int = 0,
    /** Phase 15.2: (sentenceIndex, nonce). A new nonce re-scrolls even to the same index. */
    followTrigger: Pair<Int, Long>? = null,
    followAnchorFraction: Float = 0.4f,
    /** Phase 15.2: dim everything but the spoken sentence's paragraph. */
    focusMode: Boolean = false,
    onUserScrollStarted: () -> Unit = {},
    autoScrollEnabled: Boolean = false,
    autoScrollSpeed: Int = 4,
    onAutoScrollStopped: () -> Unit = {},
    gestureControls: ReaderGestureControls? = null,
    onTapZone: ((Int)->Unit)? = null,
    onPageTurnHaptic: () -> Unit = {},
    targetPageTrigger: Pair<Int, Long>? = null,
    pageFlipTrigger: Pair<Int, Long>? = null,
    webActionTrigger: Pair<String, Long>? = null,
    targetAnchorTrigger: Pair<String, Long>? = null,
    targetScrollYTrigger: Pair<Int, Long>? = null,
    forceScrollMode: Boolean = false,
    onPageStateChanged: (currentPage: Int, totalPages: Int) -> Unit = { _, _ -> },
    onCenterTapped: () -> Unit = {},
    onExternalLinkClicked: (String) -> Unit = {},
    onInternalLinkClicked: (String) -> Unit = {},
    onFootnoteLinkClicked: (String) -> Unit = {},
    onFootnoteBacklinkClicked: (String) -> Unit = {},
    onHighlightTapped: (Long) -> Unit = {},
    /**
     * The word being spoken, painted on top of the sentence highlight. Null or a clear
     * frame removes it. Additive and defaulted: a caller that knows nothing about TTS
     * word paint behaves exactly as before.
     */
    wordPaint: com.example.tts.WordPaintFrame? = null,
    onScreenfulsChanged: ((Int,Int) -> Unit)? = null,
    modifier: Modifier = Modifier,
    onDocumentPresented: () -> Unit = {},
    onChapterSurfaceEvent: ((ChapterSurfaceEvent) -> Unit)? = null,
    captureHandoffAnchor: Boolean = false,
    onHandoffAnchorCaptured: (Int) -> Unit = {},
    initialHandoffSentence: Int? = null,
    initialHandoffRatio: Float? = null,
    initialPagedRatio: Float? = null,
    onAxisStateChanged: (ReaderAxisState) -> Unit = {},
    navigationSequence: Long = 0L
) {
    val context = LocalContext.current
    val readingAidsScript = remember(context) { context.assets.open("reader-aids.js").bufferedReader().use { it.readText() } }
    val publisherFontScript = remember(context) { context.assets.open("reader-publisher-fonts.js").bufferedReader().use { it.readText() } }
    val typographyAidsScript = remember(context) { context.assets.open("reader-typography-aids.js").bufferedReader().use { it.readText() } }
    val compatibilityScript = remember(context) { context.assets.open("reader-compatibility.js").bufferedReader().use { it.readText() } }
    val lifecycleOwner = LocalLifecycleOwner.current
    var isLifecycleResumed by remember(lifecycleOwner) {
        mutableStateOf(lifecycleOwner.lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var zipHolder by remember(fileKey, isDirectPath) { mutableStateOf<EpubZipHolder?>(null) }
    var zipOpenCompleted by remember(fileKey, isDirectPath) { mutableStateOf(fileKey.isBlank()) }
    var webViewRef by remember { mutableStateOf<LexiBookWebView?>(null) }
    var surfaceRef by remember { mutableStateOf<ReaderChapterSurface<LexiBookWebView>?>(null) }
    var lastLoadedKey by remember { mutableStateOf("") }
    var pageLoadedKey by remember { mutableStateOf("") }
    var renderGeneration by remember { mutableIntStateOf(0) }
    var consecutiveRendererFailures by remember { mutableIntStateOf(0) }
    val effectivePagedMode = IN_WEBVIEW_PAGING_ENABLED
    val latestEnableSentenceTap by rememberUpdatedState(enableSentenceTap)
    val latestOnSentenceTapped by rememberUpdatedState(onSentenceTapped)
    val latestOnPullPrev by rememberUpdatedState(onPullPrevChapter)
    val latestOnPullProgress by rememberUpdatedState(onPullProgress)
    val latestAnchoredTerms by rememberUpdatedState(anchoredTerms)
    val latestOnPullNext by rememberUpdatedState(onPullNextChapter)
    val latestOnEndOfBook by rememberUpdatedState(onEndOfBookReached)
    val latestScreenfuls by rememberUpdatedState(onScreenfulsChanged)
    val latestOnScroll by rememberUpdatedState(onScrollChanged)
    val latestOnScrollFraction by rememberUpdatedState(onScrollFractionChanged)
    val latestOnDocumentPresented by rememberUpdatedState(onDocumentPresented)
    val latestOnChapterSurfaceEvent by rememberUpdatedState(onChapterSurfaceEvent)
    val latestOnAxisStateChanged by rememberUpdatedState(onAxisStateChanged)
    val latestInitialPagedRatio by rememberUpdatedState(initialPagedRatio)
    val latestCaptureHandoffAnchor by rememberUpdatedState(captureHandoffAnchor)
    val latestOnHandoffAnchorCaptured by rememberUpdatedState(onHandoffAnchorCaptured)
    val latestInitialHandoffSentence by rememberUpdatedState(initialHandoffSentence)
    val latestInitialHandoffRatio by rememberUpdatedState(initialHandoffRatio)
    val latestFractionTrigger by rememberUpdatedState(scrollFractionTrigger)
    val latestFocusMode by rememberUpdatedState(focusMode)
    val latestFollowAnchorFraction by rememberUpdatedState(followAnchorFraction)
    val latestOnTextSelected by rememberUpdatedState(onTextSelectedWithSentence)
    val latestOnTextSelectedRect by rememberUpdatedState(onTextSelectedWithRect)
    val latestOnPageStateChanged by rememberUpdatedState(onPageStateChanged)
    val latestOnCenterTapped by rememberUpdatedState(onCenterTapped)
    val latestOnExternalLink by rememberUpdatedState(onExternalLinkClicked)
    val latestOnInternalLink by rememberUpdatedState(onInternalLinkClicked)
    val latestOnFootnoteLink by rememberUpdatedState(onFootnoteLinkClicked)
    val latestOnFootnoteBacklink by rememberUpdatedState(onFootnoteBacklinkClicked)
    val latestOnHighlightTapped by rememberUpdatedState(onHighlightTapped)
    val latestSettings by rememberUpdatedState(readerSettings)
    val latestForceScroll by rememberUpdatedState(forceScrollMode)
    val latestActiveSentence by rememberUpdatedState(activeSentenceIndex)
    val latestInitialPage by rememberUpdatedState(initialPageOnLoad)
    val latestInitialAnchor by rememberUpdatedState(initialAnchorOnLoad)
    val latestInitialScrollY by rememberUpdatedState(initialScrollY)
    val latestOnUserScrollStarted by rememberUpdatedState(onUserScrollStarted)
    val latestAutoScrollEnabled by rememberUpdatedState(autoScrollEnabled)
    val latestAutoScrollStopped by rememberUpdatedState(onAutoScrollStopped)
    val latestTapZone by rememberUpdatedState(onTapZone)
    val latestPageTurnHaptic by rememberUpdatedState(onPageTurnHaptic)
    // One application per composition: a pull-to-turn, a chapter change or a reload must
    // not re-apply an offset that belongs to the chapter the user has already left.
    val initialScrollApplied = remember { java.util.concurrent.atomic.AtomicBoolean(false) }
    val latestHasPrevChapter by rememberUpdatedState(hasPrevChapter)
    val latestHasNextChapter by rememberUpdatedState(hasNextChapter)
    val latestZipHolder by rememberUpdatedState(zipHolder)
    val latestHighlights by rememberUpdatedState(chapterHighlights)
    val effectiveBgColor = remember(readerSettings.themeMode, readerSettings.customThemeBgHex) {
        if (readerSettings.themeMode == ReaderThemeMode.CUSTOM) {
            runCatching { Color(android.graphics.Color.parseColor(readerSettings.customThemeBgHex)) }
                .getOrDefault(readerSettings.themeMode.background)
        } else {
            readerSettings.themeMode.background
        }
    }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> {
                    isLifecycleResumed = true
                    surfaceRef?.resumeRendering()
                }
                Lifecycle.Event.ON_PAUSE -> {
                    isLifecycleResumed = false
                    surfaceRef?.pauseRendering()
                }
                Lifecycle.Event.ON_DESTROY -> {
                    isLifecycleResumed = false
                    surfaceRef?.dispose()
                    surfaceRef = null
                    webViewRef = null
                }
                else -> Unit
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose {
            lifecycleOwner.lifecycle.removeObserver(observer)
        }
    }
LaunchedEffect(fileKey, isDirectPath) {
zipOpenCompleted = false
val previous = zipHolder
zipHolder = null
previous?.close()
if (fileKey.isNotBlank()) {
val opened = withContext(Dispatchers.IO) {
EpubParser.openReadableZip(context, fileKey, isDirectPath)
}
zipHolder = opened?.let { (zip, temp) -> EpubZipHolder(zip, temp) }
}
zipOpenCompleted = true
}
DisposableEffect(fileKey, isDirectPath) {
onDispose {
zipHolder?.close()
zipHolder = null
}
}
val contentKey = remember(fileKey, chapterPayload.chapterIndex, chapterPayload.htmlWithSentenceSpans,
    renderGeneration, anchoredTerms, navigationSequence) {
    readerDocumentLoadKey(fileKey, chapterPayload.chapterIndex, chapterPayload.htmlWithSentenceSpans,
        renderGeneration, anchoredTerms.hashCode(), navigationSequence)
}
val latestContentKey by rememberUpdatedState(contentKey)
fun isRequested(wv: LexiBookWebView): Boolean =
    !wv.isDestroyedOrDead && wv === webViewRef && lastLoadedKey == latestContentKey
fun isDisplayed(wv: LexiBookWebView): Boolean =
    isRequested(wv) && wv.chapterLoadToken != 0L && wv.initializedChapterToken == wv.chapterLoadToken

    LaunchedEffect(captureHandoffAnchor, pageLoadedKey, isLifecycleResumed) {
        if (!captureHandoffAnchor || !isLifecycleResumed) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (!isDisplayed(wv)) return@LaunchedEffect
        val token = wv.chapterLoadToken
        wv.evaluateJavascript(buildVisibleFlowSentenceProbe()) { result ->
            if (latestCaptureHandoffAnchor && isDisplayed(wv) && wv.chapterLoadToken == token) {
                latestOnHandoffAnchorCaptured(result?.toIntOrNull() ?: -1)
            }
        }
    }

// Frame-clock native scroll only while this exact chapter is displayed. The
// loop is cancelled by lifecycle, token change, settings or user touch.
LaunchedEffect(autoScrollEnabled, autoScrollSpeed, pageLoadedKey, isLifecycleResumed) {
    val wv = webViewRef ?: return@LaunchedEffect
    if (!autoScrollEnabled || !isLifecycleResumed || !isDisplayed(wv) || IN_WEBVIEW_PAGING_ENABLED) return@LaunchedEffect
    if (wv.isLogicalScrollerX) {
        latestAutoScrollStopped()
        return@LaunchedEffect
    }
    val integrator = ReaderAutoScrollIntegrator(autoScrollSpeed, wv.resources.displayMetrics.density)
    var lastReport = 0L
    var lastPosition = wv.scrollY
    try {
        while (latestAutoScrollEnabled && isDisplayed(wv)) {
            val now = withFrameNanos { it }
            if (!latestAutoScrollEnabled || !isDisplayed(wv) || wv.isLogicalScrollerX) break
            if (wv.hasActiveJsSelection || !wv.canScrollVertically(1)) {
                latestAutoScrollStopped()
                break
            }
            val step = integrator.frame(now)
            if (step > 0) wv.scrollBy(0,step)
            // Tiny per-frame deltas do not pass the normal >24px scroll filter.
            // Report actual cumulative position at a bounded rate, never per frame.
            if (now-lastReport >= 250_000_000L && lastPosition != wv.scrollY) {
                lastReport=now
                lastPosition=wv.scrollY
                latestOnScroll(lastPosition)
                latestOnScrollFraction(wv.currentScrollFraction())
            }
        }
    } finally {
        if (isDisplayed(wv) && !wv.isDestroyedOrDead && lastPosition != wv.scrollY) {
            latestOnScroll(wv.scrollY)
            latestOnScrollFraction(wv.currentScrollFraction())
        }
    }
}
LaunchedEffect(onTapZone != null, pageLoadedKey, isLifecycleResumed) {
    val wv=webViewRef ?: return@LaunchedEffect
    if(isLifecycleResumed && isDisplayed(wv)) wv.evaluateJavascript("window.__lexiCustomTapZones = ${onTapZone != null};",null)
}
LaunchedEffect(readerSettings, forceScrollMode, contentKey, pageLoadedKey, isLifecycleResumed) {
val wv = webViewRef ?: return@LaunchedEffect
if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead &&
    (wv.appliedReaderSettings != readerSettings || wv.appliedForceScroll != forceScrollMode)) {
runCatching {
val previousSettings = wv.appliedReaderSettings
val preserveAnchor = previousSettings != null && readerSettings.typographyDiffersFrom(previousSettings) && !IN_WEBVIEW_PAGING_ENABLED
wv.appliedReaderSettings = readerSettings
wv.appliedForceScroll = forceScrollMode
val fonts = buildFontFaceInjectionScript(readerSettings.customFontName, readerSettings.typography.roleFonts, readerSettings.publisherFonts)
val theme = buildThemeInjectionScript(readerSettings, forceScrollMode)
val custom = buildUserCustomCssScript(readerSettings.customCss)
val pagedFlag = if (IN_WEBVIEW_PAGING_ENABLED) "true" else "false"
val aidsChanged = previousSettings == null || previousSettings.focus.documentOnly() != readerSettings.focus.documentOnly()
val aids = if (aidsChanged) buildReadingAidsInjectionScript(readerSettings) + "; " + buildHighlightsInjectionScript(latestHighlights) +
    "; window.lexiRepaintWordHighlight && window.lexiRepaintWordHighlight();" else ""
val update = "$fonts; $theme; $custom; $aids; window.__lexiPagedMode = $pagedFlag; window.LexiCompat && window.LexiCompat.apply(window.__lexiCompatConfig); window.lexiRecalcPagination && window.lexiRecalcPagination();"
wv.evaluateJavascript(if (preserveAnchor) buildScrollTypographyUpdateScript(update) else update, null)
}
}
}
LaunchedEffect(chapterHighlights, pageLoadedKey, isLifecycleResumed) {
val wv = webViewRef ?: return@LaunchedEffect
if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
runCatching {
wv.evaluateJavascript(buildHighlightsInjectionScript(chapterHighlights), null)
}
}
}
LaunchedEffect(activeSentenceIndex, pageLoadedKey, isLifecycleResumed) {
val wv = webViewRef ?: return@LaunchedEffect
if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
val isActive = if (activeSentenceIndex >= 0) "true" else "false"
runCatching {
wv.evaluateJavascript(
// shouldScroll = false: painting the highlight and moving the page are two jobs
// now. Follow moves the page (Phase 15.2); if this scrolled too, one sentence
// advance would issue two competing scrolls.
"window.__lexiTtsActive = $isActive; window.lexiHighlightSentence && window.lexiHighlightSentence($activeSentenceIndex, false);",
null
)
}
}
}
LaunchedEffect(wordPaint, pageLoadedKey, isLifecycleResumed) {
    val wv = webViewRef ?: return@LaunchedEffect
    if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
        runCatching { wv.evaluateJavascript(buildWordPaintScript(wordPaint), null) }
    }
}
LaunchedEffect(followTrigger, pageLoadedKey, isLifecycleResumed) {
val trigger = followTrigger ?: return@LaunchedEffect
val wv = webViewRef ?: return@LaunchedEffect
if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
wv.scrollToSentence(trigger.first, followAnchorFraction)
}
}
LaunchedEffect(focusMode, activeSentenceIndex, pageLoadedKey, isLifecycleResumed) {
val wv = webViewRef ?: return@LaunchedEffect
if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
wv.setSentenceFocus(focusMode, activeSentenceIndex)
}
}
var lastHandledPageJumpTs by remember { mutableLongStateOf(0L) }
LaunchedEffect(targetPageTrigger, pageLoadedKey, isLifecycleResumed) {
val trigger = targetPageTrigger ?: return@LaunchedEffect
if (trigger.second == lastHandledPageJumpTs) return@LaunchedEffect
val wv = webViewRef ?: return@LaunchedEffect
if (isLifecycleResumed && pageLoadedKey == contentKey && (effectivePagedMode || wv.isLogicalScrollerX) && !wv.isDestroyedOrDead) {
lastHandledPageJumpTs = trigger.second
runCatching {
    if (wv.isLogicalScrollerX) {
        wv.evaluateJavascript("(function(){var vc=window.LexiCompat&&window.LexiCompat.vertical;if(vc&&vc.isActive())vc.goToPage(${trigger.first},'instant');})();", null)
    } else {
        wv.evaluateJavascript("window.lexiGoToPage && window.lexiGoToPage(${trigger.first}, false);", null)
    }
}
}
}
    var lastHandledFlipTs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(pageFlipTrigger, pageLoadedKey, isLifecycleResumed) {
        val trigger = pageFlipTrigger ?: return@LaunchedEffect
        if (trigger.second == lastHandledFlipTs) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            lastHandledFlipTs = trigger.second
            runCatching {
                if (effectivePagedMode) {
                    wv.evaluateJavascript("window.lexiFlipPage && window.lexiFlipPage(${trigger.first});", null)
                } else if (wv.isLogicalScrollerX) {
                    wv.evaluateJavascript(
                        "(function(){var vc=window.LexiCompat&&window.LexiCompat.vertical;if(vc&&vc.isActive()){var r=vc.step(${trigger.first});if(r.moved)return true;if(r.atBoundary&&r.boundaryDir>0&&window.LexiBridge&&window.LexiBridge.onPageBoundaryReached)window.LexiBridge.onPageBoundaryReached(1);}})();",
                        null
                    )
                } else {
                    val scrollDelta = (wv.height * 0.85f).toInt() * trigger.first
                    if (wv.canScrollVertically(trigger.first)) latestPageTurnHaptic()
                    wv.evaluateJavascript("window.scrollBy({top: $scrollDelta, behavior: 'smooth'});", null)
                }
            }
        }
    }
    LaunchedEffect(webActionTrigger, pageLoadedKey, isLifecycleResumed) {
        val trigger = webActionTrigger ?: return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && !wv.isDestroyedOrDead) {
            runCatching {
                when (trigger.first) {
                    "SELECT_ALL" -> wv.evaluateJavascript("window.lexiSelectAll && window.lexiSelectAll();", null)
                    "CLEAR_SELECTION" -> {
                        wv.finishActiveActionMode()
                        wv.evaluateJavascript("window.lexiClearSelection && window.lexiClearSelection();", null)
                    }
                }
            }
        }
    }
    var lastHandledFractionTs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(scrollFractionTrigger, pageLoadedKey, isLifecycleResumed) {
        val trigger = scrollFractionTrigger ?: return@LaunchedEffect
        if (trigger.second == lastHandledFractionTs) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            lastHandledFractionTs = trigger.second
            runCatching {
                wv.evaluateJavascript(
                    "window.lexiScrollToFraction && window.lexiScrollToFraction(${String.format(java.util.Locale.US, "%.4f", trigger.first.coerceIn(0f, 1f))});",
                    null
                )
            }
        }
    }

    var lastHandledAnchorTs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(targetAnchorTrigger, pageLoadedKey, isLifecycleResumed) {
        val trigger = targetAnchorTrigger ?: return@LaunchedEffect
        if (trigger.second == lastHandledAnchorTs) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            lastHandledAnchorTs = trigger.second
            runCatching {
                wv.evaluateJavascript(
                    "window.lexiScrollToAnchor && window.lexiScrollToAnchor(${JSONObject.quote(trigger.first)});",
                    null
                )
            }
        }
    }
    var lastHandledScrollYTs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(targetScrollYTrigger, pageLoadedKey, isLifecycleResumed) {
        val trigger = targetScrollYTrigger ?: return@LaunchedEffect
        if (trigger.second == lastHandledScrollYTs) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            lastHandledScrollYTs = trigger.second
            runCatching {
                wv.scrollTo(0, trigger.first.coerceAtLeast(0))
            }
        }
    }
Box(modifier = modifier.fillMaxSize()) {
if (consecutiveRendererFailures > 3) {
Column(
modifier = Modifier
.fillMaxSize()
.background(effectiveBgColor)
.verticalScroll(rememberScrollState())
.padding(horizontal = readerSettings.horizontalMarginDp.dp, vertical = 20.dp)
) {
Button(
onClick = {
consecutiveRendererFailures = 0
lastLoadedKey = ""
pageLoadedKey = ""
renderGeneration++
}
) {
Text("Reload Rich Chapter View")
}
Spacer(Modifier.height(16.dp))
Text(
text = chapterPayload.plainText.ifBlank { "Unable to render chapter." },
color = readerSettings.themeMode.text,
fontSize = readerSettings.fontSizeSp.sp,
lineHeight = (readerSettings.fontSizeSp * readerSettings.lineSpacing).sp
)
}
} else {
key(renderGeneration) {
AndroidView(
modifier = Modifier
.fillMaxSize()
.testTag("epub_webview"),
factory = { ctx ->
ReaderChapterSurface(ctx, createContent = {
LexiBookWebView(ctx).apply {
layoutParams = ViewGroup.LayoutParams(
ViewGroup.LayoutParams.MATCH_PARENT,
ViewGroup.LayoutParams.MATCH_PARENT
)
setBackgroundColor(effectiveBgColor.toArgb())
isHorizontalScrollBarEnabled = false
if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
}
settings.apply {
javaScriptEnabled = true
domStorageEnabled = false
cacheMode = WebSettings.LOAD_NO_CACHE
builtInZoomControls = true
displayZoomControls = false
useWideViewPort = false
loadWithOverviewMode = false
allowFileAccess = false
allowContentAccess = false
// Both default to false, but they are set explicitly so a later refactor cannot
// silently re-open file:// access to the reader's own sandbox.
@Suppress("DEPRECATION")
allowFileAccessFromFileURLs = false
@Suppress("DEPRECATION")
allowUniversalAccessFromFileURLs = false
mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
if (WebViewFeature.isFeatureSupported(WebViewFeature.ALGORITHMIC_DARKENING)) {
    WebSettingsCompat.setAlgorithmicDarkeningAllowed(this, false)
} else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
    @Suppress("DEPRECATION")
    forceDark = WebSettings.FORCE_DARK_OFF
}
}
addJavascriptInterface(
LexiWebJsBridge(
isAliveProvider = { !this@apply.isDestroyedOrDead },
enableSentenceTapProvider = { latestEnableSentenceTap },
onSentenceTappedCallback = { idx ->
post { if (isDisplayed(this@apply)) latestOnSentenceTapped(idx) }
},
onTextSelectedCallback = { rectInfo ->
post {
    if (isDisplayed(this@apply)) {
        this@apply.hasActiveJsSelection = rectInfo.text.isNotBlank()
        latestOnTextSelected(rectInfo.text, rectInfo.sentenceIndex)
        latestOnTextSelectedRect(rectInfo)
    }
}
},
onPageStateChangedCallback = { curPage, totalPages ->
post { if (isDisplayed(this@apply)) latestOnPageStateChanged(curPage, totalPages) }
},
onPageBoundaryReachedCallback = { dir ->
post {
if (!isDisplayed(this@apply)) return@post
if (dir < 0 && latestHasPrevChapter) {
latestOnPullPrev()
} else if (dir > 0) {
if (latestHasNextChapter) {
latestOnPullNext()
} else {
latestOnEndOfBook()
}
}
}
},
onCenterTappedCallback = {
post { if (isDisplayed(this@apply)) latestOnCenterTapped() }
},
onReaderTapZoneCallback = { zone ->
post { if (isDisplayed(this@apply)) latestTapZone?.invoke(zone) }
},
onExternalLinkClickedCallback = { url ->
post { if (isDisplayed(this@apply)) latestOnExternalLink(url) }
},
onHighlightTappedCallback = { id ->
post { if (isDisplayed(this@apply)) latestOnHighlightTapped(id) }
},
onInternalLinkClickedCallback = { url ->
post { if (isDisplayed(this@apply)) latestOnInternalLink(url) }
},
onFootnoteLinkClickedCallback = { json ->
post { if (isDisplayed(this@apply)) latestOnFootnoteLink(json) }
},
onFootnoteBacklinkClickedCallback = { href ->
post { if (isDisplayed(this@apply)) latestOnFootnoteBacklink(href) }
},
onRendererAxisChangedCallback = { axisRaw, _, token ->
post {
    if (isRequested(this@apply) && chapterLoadToken == token) {
        val resolved = ReaderAxisState.resolve(
            preferredMode = latestSettings.readingMode,
            axis = ReaderDocumentAxis.fromJs(axisRaw),
            naturalAxis = lastNaturalAxis,
            horizontalOverrideActive = lastHorizontalOverrideActive,
            isFixedLayout = lastIsFixedLayout
        )
        isLogicalScrollerX = resolved.isLogicalScrollerX
        logicalAxis = resolved.axis
        if (!resolved.isLogicalScrollerX) logicalScrollState = null
        if (token != initializedChapterToken) {
            pendingAxisState = resolved
        } else {
            latestOnAxisStateChanged(resolved)
        }
    }
}
},
onChapterAxisInfoCallback = { naturalRaw, effectiveRaw, overrideActive, isFixed, token ->
post {
    if (isRequested(this@apply) && chapterLoadToken == token) {
        val natural = ReaderDocumentAxis.fromJs(naturalRaw)
        val effective = ReaderDocumentAxis.fromJs(effectiveRaw)
        lastNaturalAxis = natural
        lastHorizontalOverrideActive = overrideActive
        lastIsFixedLayout = isFixed
        val resolved = ReaderAxisState.resolve(
            preferredMode = latestSettings.readingMode,
            axis = effective,
            naturalAxis = natural,
            horizontalOverrideActive = overrideActive,
            isFixedLayout = isFixed
        )
        isLogicalScrollerX = resolved.isLogicalScrollerX
        logicalAxis = resolved.axis
        if (!resolved.isLogicalScrollerX) logicalScrollState = null
        if (token != initializedChapterToken) {
            pendingAxisState = resolved
        } else {
            latestOnAxisStateChanged(resolved)
        }
    }
}
},
onLogicalScrollChangedCallback = { state, token ->
post {
    if (isRequested(this@apply) && chapterLoadToken == token) {
        isLogicalScrollerX = true
        logicalAxis = ReaderDocumentAxis.fromJs(state.axis)
        logicalScrollState = state
        if (token != initializedChapterToken) {
            pendingLogicalState = state
        } else {
            latestOnScrollFraction(state.ratio)
            latestScreenfuls?.invoke(state.page, state.total)
        }
    }
}
}
),
"LexiBridge"
)
onPullStateChanged = { dir, prog ->
if (isDisplayed(this@apply)) latestOnPullProgress(dir, prog)
}
onPullTriggered = { dir ->
if (isDisplayed(this@apply)) when (dir) {
ChapterPullDirection.NEXT -> if (latestHasNextChapter) latestOnPullNext() else latestOnEndOfBook()
ChapterPullDirection.PREV -> if (latestHasPrevChapter) latestOnPullPrev()
ChapterPullDirection.NONE -> Unit
}
}
onScrollPositionChanged = { y ->
if (isDisplayed(this@apply)) latestOnScroll(y)
}
// `this.` because the composable above takes a parameter of the same name: an
// unqualified assignment binds to that parameter (a val) and the compiler rejects it.
// onCenterTapped below is qualified for the same reason (Phase 15.7).
this.onScrollFractionChanged = { fraction ->
if (isDisplayed(this@apply)) latestOnScrollFraction(fraction)
}
onFlipPageRequested = { delta ->
if (isDisplayed(this@apply)) {
evaluateJavascript("window.lexiFlipPage && window.lexiFlipPage($delta);", null)
}
}
this.onCenterTapped = {
if (isDisplayed(this@apply)) latestOnCenterTapped()
}
webViewClient = object : WebViewClient() {
override fun shouldOverrideUrlLoading(
view: WebView?,
request: WebResourceRequest?
): Boolean {
if ((view as? LexiBookWebView)?.isDestroyedOrDead == true) return true
val url = request?.url?.toString().orEmpty()
// Only http(s) may be handed to the host. Everything else — intent://,
// file://, content://, javascript:, custom schemes — is swallowed here.
if (!url.startsWith(EpubParser.ASSET_BASE_URL) && isSafeExternalUrl(url)) {
post { if (isDisplayed(this@apply)) latestOnExternalLink(url) }
return true
}
if (url.startsWith(EpubParser.ASSET_BASE_URL) || url.startsWith("content://") || url.startsWith("file://") || url.startsWith("about:blank#") || url.startsWith("#")) {
post { if (isDisplayed(this@apply)) latestOnInternalLink(url) }
return true
}
return true
}
override fun shouldInterceptRequest(
view: WebView?,
request: WebResourceRequest?
): WebResourceResponse? {
if ((view as? LexiBookWebView)?.isDestroyedOrDead == true) return null
val url = request?.url?.toString() ?: return null
return runCatching {
val corsHeaders = mapOf("Access-Control-Allow-Origin" to "*")
ReaderBackgroundStore.intercept(ctx,url,latestSettings.themeDecor.customBackgroundId)?.let { return@runCatching it }
if (url.startsWith("${EpubParser.ASSET_BASE_URL}__lexi_fonts/")) {
val fileName = url.removePrefix("${EpubParser.ASSET_BASE_URL}__lexi_fonts/")
val resId = when (fileName) {
"literata.ttf" -> R.font.literata
"plus_jakarta_sans.ttf" -> R.font.plus_jakarta_sans
"jetbrains_mono.ttf" -> R.font.jetbrains_mono
"atkinson_hyperlegible.ttf" -> R.font.atkinson_hyperlegible
else -> null
}
if (resId != null) {
val stream = ctx.resources.openRawResource(resId)
return@runCatching WebResourceResponse(
"font/ttf",
null,
200,
"OK",
corsHeaders,
stream
)
}
if (fileName.startsWith("custom/")) {
val decoded = URLDecoder.decode(
fileName.removePrefix("custom/"),
StandardCharsets.UTF_8.name()
)
val fontDir = File(ctx.filesDir, "custom_fonts")
val target = com.example.data.prefs.ReaderFontFiles.find(fontDir,decoded)
if (target != null && target.exists()) {
val mime = com.example.data.prefs.ReaderFontFiles.mime(target)
return@runCatching WebResourceResponse(
mime,
null,
200,
"OK",
corsHeaders,
FileInputStream(target)
)
}
}
}
val holder = latestZipHolder
val data = holder?.readResource(url)
if (data != null) {
return@runCatching WebResourceResponse(
data.mimeType,
"UTF-8",
200,
"OK",
corsHeaders,
ByteArrayInputStream(data.bytes)
)
}
if (url.startsWith(EpubParser.ASSET_BASE_URL) ||
url.startsWith("http://") ||
url.startsWith("https://")
) {
return@runCatching WebResourceResponse(
"text/plain",
"UTF-8",
404,
"Not Found",
corsHeaders,
ByteArrayInputStream(ByteArray(0))
)
}
null
}.getOrNull()
}
override fun onPageFinished(view: WebView?, url: String?) {
super.onPageFinished(view, url)
val wv = view as? LexiBookWebView ?: return
if (!isRequested(wv)) return
val surface = wv.parent as? ReaderChapterSurface<*> ?: return
surface.acceptDocument { token ->
    if (!isRequested(wv) || wv.chapterLoadToken != token) return@acceptDocument
val anchoredJson = JSONArray().apply {
    latestAnchoredTerms.filter { it.termScope == "WORD" && it.isEnabled }.forEach { term ->
        put(
            JSONObject().apply {
                put("sentenceIndex", term.sentenceIndex)
                put("startOffset", term.startOffset)
                put("endOffset", term.endOffset)
                put("findText", term.findText)
                put("replaceWith", term.replaceWith)
            }
        )
    }
}
val settingsNow = latestSettings
val isPagedNow = IN_WEBVIEW_PAGING_ENABLED
wv.appliedReaderSettings = settingsNow
wv.appliedForceScroll = latestForceScroll
wv.evaluateJavascript(buildFontFaceInjectionScript(settingsNow.customFontName, settingsNow.typography.roleFonts, settingsNow.publisherFonts), null)
wv.evaluateJavascript(publisherFontScript, null)
wv.evaluateJavascript(buildThemeInjectionScript(settingsNow, latestForceScroll), null)
wv.evaluateJavascript(buildUserCustomCssScript(settingsNow.customCss), null)
wv.evaluateJavascript(buildHighlightsInjectionScript(latestHighlights), null)
// Apply text edits before measuring the final destination, not on a delayed timer.
wv.evaluateJavascript("window.lexiApplyAnchoredTerms && window.lexiApplyAnchoredTerms($anchoredJson);", null)
wv.evaluateJavascript(readingAidsScript, null)
wv.evaluateJavascript(typographyAidsScript, null)
wv.evaluateJavascript(compatibilityScript, null)
wv.evaluateJavascript("window.__lexiCustomTapZones = ${latestTapZone != null};",null)
if (settingsNow.focus.bionic || settingsNow.focus.firstWord) {
    wv.evaluateJavascript(buildReadingAidsInjectionScript(settingsNow), null)
    wv.evaluateJavascript(buildHighlightsInjectionScript(latestHighlights), null)
}
wv.evaluateJavascript("window.lexiApplyTypographyAids && document.body && window.lexiApplyTypographyAids(document.body, window.__lexiTypographyConfig);", null)
wv.evaluateJavascript("window.LexiCompat && window.LexiCompat.apply(window.__lexiCompatConfig);", null)
val initPage = latestInitialPage
val initAnchor = latestInitialAnchor
val activeIdx = latestActiveSentence
val restoreY = if (!initialScrollApplied.get()) latestInitialScrollY else 0
// If a mode-switch fraction is queued, restore it before the visual-state
// handshake, rather than paint the old Flow offset and move on the next frame.
val initialFraction = latestFractionTrigger?.takeUnless { it.second == lastHandledFractionTs }
val fractionScript = initialFraction?.let {
    val fraction = it.first.coerceIn(0f, 1f)
    "window.scrollTo({top:Math.max(0,document.documentElement.scrollHeight-window.innerHeight)*$fraction,behavior:'instant'});"
}.orEmpty()
// For a mode handoff only, the outgoing sentence is more reliable than the
// old pixel offset or a ratio measured by a different engine. Speech follow
// remains authoritative when enabled. Everything is positioned before reveal.
val handoffScript = if (latestInitialHandoffSentence != null && latestFocusMode && activeIdx >= 0) {
    buildFlowSpeechHandoffPositionScript(activeIdx, latestFollowAnchorFraction)
} else buildFlowHandoffPositionScript(latestInitialHandoffSentence, latestInitialHandoffRatio, false)
surface.present(token, buildScrollChapterPositionScript(initPage, initAnchor, activeIdx, restoreY, isPagedNow, latestInitialPagedRatio) + "\n" + fractionScript + "\n" + handoffScript, canPresent = { isRequested(wv) && wv.chapterLoadToken == token }) {
    if (!isRequested(wv) || wv.chapterLoadToken != token) return@present
    consecutiveRendererFailures = 0
    initialScrollApplied.set(true)
    wv.initializedChapterToken = token
    // Publishing the loaded key only now keeps queued effects away from the outgoing document.
    pageLoadedKey = lastLoadedKey
    initialFraction?.let { lastHandledFractionTs = it.second }
    latestOnDocumentPresented()
    wv.pendingAxisState?.let { axisState ->
        wv.isLogicalScrollerX = axisState.isLogicalScrollerX
        wv.logicalAxis = axisState.axis
        if (!axisState.isLogicalScrollerX) wv.logicalScrollState = null
        latestOnAxisStateChanged(axisState)
    }
    wv.pendingAxisState = null
    val bufferedLogical = wv.pendingLogicalState
    wv.pendingLogicalState = null
    if (wv.isLogicalScrollerX) {
        bufferedLogical?.let { state ->
            wv.logicalAxis = ReaderDocumentAxis.fromJs(state.axis)
            wv.logicalScrollState = state
            latestOnScrollFraction(state.ratio)
            latestScreenfuls?.invoke(state.page, state.total)
        }
    } else {
        // The real restored position becomes authoritative. Loading-time scroll events were suppressed.
        latestOnScroll(wv.scrollY)
        latestOnScrollFraction(wv.currentScrollFraction())
    }
}
}
}
override fun onRenderProcessGone(
view: WebView?,
detail: RenderProcessGoneDetail?
): Boolean {
Log.w(
"EpubWebView",
"WebView renderer terminated (didCrash=${detail?.didCrash()}); recovering cleanly."
)
val dead = view as? LexiBookWebView
if (dead?.isDestroyedOrDead == true) return true
val owner = dead?.parent as? ReaderChapterSurface<*>
if (owner != null) owner.dispose()
else if (dead != null) destroyWebViewSafely(dead)
if (owner !== surfaceRef) return true
webViewRef = null
lastLoadedKey = ""
pageLoadedKey = ""
consecutiveRendererFailures++
if (consecutiveRendererFailures <= 3) {
renderGeneration++
}
return true
}
}
}
}, destroyContent = ::destroyWebViewSafely).also {
    surfaceRef = it
    it.onSurfaceEvent = { ev -> latestOnChapterSurfaceEvent?.invoke(ev) }
}
},
update = { surface ->
if (!surface.isDisposed && zipOpenCompleted && lastLoadedKey != contentKey) {
lastLoadedKey = contentKey
pageLoadedKey = ""
webViewRef = null // outgoing renderer is now display-only
val (wv, token) = surface.beginLoad(effectiveBgColor.toArgb()) {
    lastLoadedKey = ""
} ?: return@AndroidView
webViewRef = wv
wv.hasPrevChapter = hasPrevChapter
wv.hasNextChapter = hasNextChapter
wv.isPagedMode = effectivePagedMode
wv.setBackgroundColor(effectiveBgColor.toArgb())
wv.chapterLoadToken = token
wv.onUserScrollStarted = {
    if (isDisplayed(wv)) latestOnUserScrollStarted()
}
wv.onAutoScrollTouch = {
    if (isDisplayed(wv) && latestAutoScrollEnabled) latestAutoScrollStopped()
}
Log.d("LexiReaderRender", "scroll load chapter=${chapterPayload.chapterIndex} token=$token")
wv.loadDataWithBaseURL(
chapterPayload.baseUrl,
stampReaderChapterDocument(chapterPayload.htmlWithSentenceSpans, token),
"text/html",
"UTF-8",
null
)
}
webViewRef?.takeIf { !it.isDestroyedOrDead }?.let { wv ->
    val enabled = onScreenfulsChanged != null
    if (enabled && wv.onScreenfulsChanged == null) {
        wv.onScreenfulsChanged = { page, count -> if (isDisplayed(wv)) latestScreenfuls?.invoke(page,count) }
        wv.invalidate()
    } else if (!enabled) {
        wv.onScreenfulsChanged = null
    }
    wv.hasPrevChapter = hasPrevChapter
    wv.hasNextChapter = hasNextChapter
    wv.isPagedMode = effectivePagedMode
    wv.gestureControls = gestureControls?.let { controls ->
        controls.copy(onPreview={value->if(isDisplayed(wv))controls.onPreview(value)},
            onFinished={value->if(isDisplayed(wv))controls.onFinished(value)})
    }
    wv.setBackgroundColor(effectiveBgColor.toArgb())
}
},
onRelease = { surface ->
surface.dispose()
if (surfaceRef === surface) {
    surfaceRef = null
    webViewRef = null
}
}
)
}
}
}
}
private fun Color.toCssHex(): String {
val argb = this.toArgb()
return String.format(Locale.US, "#%06X", argb and 0xFFFFFF)
}
internal fun escapeForJsSingleQuotedString(raw: String): String {
    return raw
        .replace("\\", "\\\\")
        .replace("'", "\\'")
        .replace("\r", "")
        .replace("\n", " ")
}

internal fun buildReadingAidsInjectionScript(settings: ReaderSettings): String =
    "window.lexiApplyReadingAids && window.lexiApplyReadingAids(${settings.focus.bionic},${settings.focus.firstWord});"

internal fun buildHighlightsInjectionScript(highlights: List<BookmarkEntity>): String {
    val arr = JSONArray()
    highlights.filter { it.type == "HIGHLIGHT" }.forEach { hl ->
        arr.put(
            JSONObject().apply {
                put("id", hl.id)
                put("sentenceIndex", hl.sentenceIndex)
                put("startOffset", hl.startOffset)
                put("endOffset", hl.endOffset)
                put("word", hl.selectedText)
                put("highlightAll", hl.highlightAll)
                put("colorHex", com.example.data.prefs.readerColorHex(hl.colorHex) ?: "#FFEB3B")
                put("style", com.example.data.prefs.ReaderAnnotationStyle.fromStored(hl.highlightStyle).name)
            }
        )
    }
    return "window.lexiApplyUserHighlights && window.lexiApplyUserHighlights($arr);"
}

internal fun buildFontFaceInjectionScript(customFontName: String = "", roleFonts: com.example.data.prefs.ReaderRoleFonts = com.example.data.prefs.ReaderRoleFonts(),
    publisherFonts:com.example.data.prefs.ReaderPublisherFonts=com.example.data.prefs.ReaderPublisherFonts()): String {
    val customRule = if (customFontName.isNotBlank()) {
        val safeName = java.net.URLEncoder.encode(customFontName, StandardCharsets.UTF_8.name())
        """
        @font-face {
            font-family: 'LexiUserCustom';
            src: url('${EpubParser.ASSET_BASE_URL}__lexi_fonts/custom/$safeName');
        }
        """.trimIndent()
    } else ""
    val publisherAliases=publisherFonts.entries().mapIndexed{i,m->"LexiPublisherFont$i" to m.font}
    val roleRules = (roleFonts.entries()+publisherAliases).mapNotNull { (alias, role) ->
        val name = role.safeCustomName().takeIf { it.isNotBlank() } ?: return@mapNotNull null
        val encoded = java.net.URLEncoder.encode(name, StandardCharsets.UTF_8.name())
        "@font-face {font-family:'$alias';src:url('${EpubParser.ASSET_BASE_URL}__lexi_fonts/custom/$encoded');}"
    }.joinToString("\n")
    val fontCss = """
        @font-face {
            font-family: 'LexiLiterata';
            src: url('${EpubParser.ASSET_BASE_URL}__lexi_fonts/literata.ttf') format('truetype');
        }
        @font-face {
            font-family: 'LexiSans';
            src: url('${EpubParser.ASSET_BASE_URL}__lexi_fonts/plus_jakarta_sans.ttf') format('truetype');
        }
        @font-face {
            font-family: 'LexiMono';
            src: url('${EpubParser.ASSET_BASE_URL}__lexi_fonts/jetbrains_mono.ttf') format('truetype');
        }
        @font-face {
            font-family: 'LexiDyslexia';
            src: url('${EpubParser.ASSET_BASE_URL}__lexi_fonts/atkinson_hyperlegible.ttf') format('truetype');
        }
        $customRule
        $roleRules
    """.trimIndent()
    val escaped = escapeForJsSingleQuotedString(fontCss)

    return """
        (function(){
          var parent = document.head || document.documentElement;
          if (!parent) return;
          var el = document.getElementById('lexi-fonts-style');
          if (!el) {
            el = document.createElement('style');
            el.id = 'lexi-fonts-style';
            parent.appendChild(el);
          }
          if (el.textContent !== '$escaped') el.textContent = '$escaped';
        })();
    """.trimIndent()
}

/** Preserve the same visible sentence/character and its vertical offset while applying
 * a deliberate style change. No delayed callback that can override later user navigation. */
internal fun buildScrollTypographyUpdateScript(update: String): String = """
    (function(){
      var anchor = null, oldTop = 0, textRange = null, verticalSentenceIdx = -1;
      try {
        var vcBefore = window.LexiCompat && window.LexiCompat.vertical;
        if (vcBefore && vcBefore.isActive && vcBefore.isActive()) {
          verticalSentenceIdx = vcBefore.getVisibleSentenceIndex ? vcBefore.getVisibleSentenceIndex() : -1;
          if (verticalSentenceIdx >= 0) {
            anchor = document.querySelector('.lexi-s[data-idx="' + verticalSentenceIdx + '"]');
          }
        } else {
          var selection = window.getSelection && window.getSelection();
          if (!selection || selection.isCollapsed) {
            var nodes = document.body ? document.body.querySelectorAll('.lexi-s[data-idx]') : [];
            for (var i = 0; i < nodes.length && !anchor; i++) {
              var rects = nodes[i].getClientRects();
              for (var j = 0; j < rects.length; j++) {
                var r = rects[j];
                if (r.bottom <= 0 || r.top >= window.innerHeight || r.right <= r.left) continue;
                anchor = nodes[i]; oldTop = r.top;
                if (document.caretRangeFromPoint) {
                  var caret = document.caretRangeFromPoint(Math.max(1,r.left+2), Math.max(1,(r.top+r.bottom)/2));
                  if (caret && anchor.contains(caret.startContainer)) {
                    textRange = caret.cloneRange();
                    if (textRange.startContainer.nodeType === 3 && textRange.startOffset < textRange.startContainer.length)
                      textRange.setEnd(textRange.startContainer,textRange.startOffset+1);
                  }
                }
                break;
              }
            }
          }
        }
      } catch (e) {}
      $update
      try {
        var vcAfter = window.LexiCompat && window.LexiCompat.vertical;
        if (vcAfter && vcAfter.isActive && vcAfter.isActive()) {
          var idxNow = verticalSentenceIdx >= 0 ? verticalSentenceIdx
            : (anchor && anchor.getAttribute ? parseInt(anchor.getAttribute('data-idx'), 10) : -1);
          if (isFinite(idxNow) && idxNow >= 0) {
            vcAfter.revealSentence(idxNow, 'instant');
          }
        } else if (anchor && document.body.contains(anchor)) {
          if (verticalSentenceIdx >= 0) {
            try { document.documentElement.scrollLeft = 0; if (document.body) document.body.scrollLeft = 0; } catch (e0) {}
            anchor.scrollIntoView({ behavior: 'instant', block: 'start' });
          } else {
            var next = textRange ? textRange.getBoundingClientRect() : anchor.getBoundingClientRect();
            if (next && isFinite(next.top) && Math.abs(next.top-oldTop) >= 1)
              window.scrollBy(0,next.top-oldTop);
          }
        }
      } catch (e) {}
    })();
""".trimIndent()

internal fun buildThemeInjectionScript(
    settings: ReaderSettings,
    forceScrollMode: Boolean = false
): String {
    val theme = settings.themeMode
    val isCustom = theme == ReaderThemeMode.CUSTOM
    val bgColorObj = if (isCustom) {
        runCatching { Color(android.graphics.Color.parseColor(settings.customThemeBgHex)) }.getOrDefault(theme.background)
    } else theme.background
    val textColorObj = if (isCustom) {
        runCatching { Color(android.graphics.Color.parseColor(settings.customThemeTextHex)) }.getOrDefault(theme.text)
    } else theme.text
    val isDarkEffective = if (isCustom) {
        androidx.core.graphics.ColorUtils.calculateLuminance(bgColorObj.toArgb()) < 0.45
    } else theme.isDark

    val bgHex = bgColorObj.toCssHex()
    val textHex = textColorObj.toCssHex()
    val hiBgHex = theme.highlightBg.toCssHex()
    val hiTextHex = theme.highlightText.toCssHex()
    // The live word is painted by a CSS Custom Highlight, not by a class, so it needs its
    // own `::highlight()` rule. The tint is a wash of the theme's highlight TEXT colour
    // laid over the sentence fill at low alpha: on a light theme that darkens the fill,
    // on a dark theme it lightens it. Nothing is inverted, nothing is opaque, and the
    // sentence keeps the stronger base highlight underneath.
    val hiTextArgb = theme.highlightText.toArgb()
    val hiTextRgb = String.format(
        Locale.US,
        "%d, %d, %d",
        (hiTextArgb shr 16) and 0xFF,
        (hiTextArgb shr 8) and 0xFF,
        hiTextArgb and 0xFF
    )
    val wordTintCss = "rgba($hiTextRgb, 0.16)"
    val wordGlowCss = "rgba($hiTextRgb, 0.55)"
    val linkHex = if (isCustom && settings.customThemeLinkHex.isNotBlank()) {
        runCatching { Color(android.graphics.Color.parseColor(settings.customThemeLinkHex)).toCssHex() }
            .getOrDefault(if (isDarkEffective) "#8CC4FF" else "#1D60A6")
    } else if (isDarkEffective) "#8CC4FF" else "#1D60A6"
    val borderHex = if (isDarkEffective) "#444C5C" else "#C8C2B8"

    val typography = settings.typography
    val usePublisher = settings.usePublisherStyling
    val publisherBase = usePublisher && typography.publisherTypography
    val layout = typography.layout
    val overrideSize = if (!usePublisher) true else if (publisherBase) {
        typography.effectiveOverride(com.example.data.prefs.TypographyOverrideField.TEXT_SIZE)
    } else {
        typography.overrideTextSize || layout.scale() != 1f
    }
    val overrideLineSpacing = !usePublisher || typography.effectiveOverride(com.example.data.prefs.TypographyOverrideField.LINE_SPACING)
    val overrideParaSpacing = if (!usePublisher) true else if (publisherBase) {
        typography.effectiveOverride(com.example.data.prefs.TypographyOverrideField.PARAGRAPH_SPACING)
    } else {
        typography.overrideParagraphSpacing
    }
    val overrideStoryFont = typography.effectiveOverride(com.example.data.prefs.TypographyOverrideField.STORY_FONT)
    val overrideTextAlign = typography.effectiveOverride(com.example.data.prefs.TypographyOverrideField.TEXT_ALIGN)

    val fontSizePx = layout.effectiveFont(settings.fontSizeSp, publisherBase && !overrideSize)
    val lineHeight = String.format(Locale.US, "%.2f", settings.lineSpacing.coerceIn(1.0f, 2.2f))
    val paraSpacing = String.format(Locale.US, "%.2fem", settings.paragraphSpacingEm.coerceIn(0f, 2.0f))
    val marginPx = settings.horizontalMarginDp.coerceIn(8, 48)
    val isPaged = IN_WEBVIEW_PAGING_ENABLED
    val margins = layout.margins(marginPx,isPaged)
    val customMargins = layout.independentMargins || layout.scaleMargins
    // Preserve the legacy stylesheet byte-for-byte for readers who haven't chosen
    // advanced margins. Opt-in split margins belong to the body only, not twice.
    val customScrollMarginCss = if (!isPaged && customMargins)
        "html {padding:0!important;} html>body {padding:${margins.top}px ${margins.right}px ${margins.bottom}px ${margins.left}px!important;}" else ""
    val rootTypography = buildString {
        if (!publisherBase || overrideSize) append("font-size: ${fontSizePx}px !important; ")
        if (overrideLineSpacing) append("line-height: $lineHeight !important;")
    }.trim()
    val explicitFontStack: String? = if (!usePublisher) {
        when (settings.fontFamily) {
            ReaderFontFamily.ORIGINAL -> "LexiLiterata, Georgia, serif"
            ReaderFontFamily.SERIF -> "LexiLiterata, Georgia, serif"
            ReaderFontFamily.SANS_SERIF -> "LexiSans, sans-serif"
            ReaderFontFamily.MONOSPACE -> "LexiMono, monospace"
            ReaderFontFamily.DYSLEXIA -> "LexiDyslexia, LexiSans, sans-serif"
            ReaderFontFamily.CUSTOM -> if (settings.customFontName.isNotBlank()) "'LexiUserCustom', sans-serif" else "sans-serif"
        }
    } else if (overrideStoryFont) {
        when (settings.fontFamily) {
            ReaderFontFamily.ORIGINAL -> null
            ReaderFontFamily.SERIF -> "LexiLiterata, Georgia, serif"
            ReaderFontFamily.SANS_SERIF -> "LexiSans, sans-serif"
            ReaderFontFamily.MONOSPACE -> "LexiMono, monospace"
            ReaderFontFamily.DYSLEXIA -> "LexiDyslexia, LexiSans, sans-serif"
            ReaderFontFamily.CUSTOM -> if (settings.customFontName.isNotBlank()) "'LexiUserCustom', sans-serif" else "sans-serif"
        }
    } else null

    val explicitAlign: String? = if (!usePublisher) {
        when (settings.textAlign) {
            ReaderTextAlign.PUBLISHER -> "left"
            ReaderTextAlign.LEFT -> "left"
            ReaderTextAlign.JUSTIFY -> "justify"
            ReaderTextAlign.CENTER -> "center"
            ReaderTextAlign.RIGHT -> "right"
        }
    } else if (overrideTextAlign) {
        when (settings.textAlign) {
            ReaderTextAlign.PUBLISHER -> null
            ReaderTextAlign.LEFT -> "left"
            ReaderTextAlign.JUSTIFY -> "justify"
            ReaderTextAlign.CENTER -> "center"
            ReaderTextAlign.RIGHT -> "right"
        }
    } else null

    val rootLayoutCss = if (isPaged) {
        """
        html {
            background-color: $bgHex !important;
            color: $textHex !important;
            height: 100% !important;
            width: 100vw !important;
            margin: 0 !important;
            padding: 0 !important;
            overflow-x: ${if (forceScrollMode) "hidden" else "auto"} !important;
            overflow-y: hidden !important;
            scrollbar-width: none !important;
            box-sizing: border-box !important;
        }
        html::-webkit-scrollbar { display: none !important; }
        body {
            background-color: $bgHex !important;
            color: $textHex !important;
            $rootTypography
            height: calc(100% - 24px) !important;
            width: auto !important;
            margin: 16px 0 !important;
            padding: 0 ${marginPx}px !important;
            box-sizing: border-box !important;
            column-width: calc(100vw - ${marginPx * 2}px) !important;
            -webkit-column-width: calc(100vw - ${marginPx * 2}px) !important;
            column-gap: ${marginPx * 2}px !important;
            -webkit-column-gap: ${marginPx * 2}px !important;
            column-fill: auto !important;
            -webkit-column-fill: auto !important;
            word-wrap: break-word !important;
            overflow-wrap: break-word !important;
        }
        figure, img, svg, table, pre, h1, h2, h3, h4, h5, h6 {
            break-inside: avoid-column;
            -webkit-column-break-inside: avoid;
        }
        html body [data-lexi-fragmentable="1"],
        .lexi-clone [data-lexi-fragmentable="1"] {
            break-inside: auto !important;
            -webkit-column-break-inside: auto !important;
            page-break-inside: auto !important;
        }
        html body table[data-lexi-fragmentable="1"] thead,
        .lexi-clone table[data-lexi-fragmentable="1"] thead {
            display: table-header-group;
        }
        html body table[data-lexi-fragmentable="1"] caption,
        .lexi-clone table[data-lexi-fragmentable="1"] caption {
            break-after: avoid-column;
            -webkit-column-break-after: avoid;
        }
        html body table[data-lexi-fragmentable="1"] tr:not([data-lexi-oversized-row="1"]),
        .lexi-clone table[data-lexi-fragmentable="1"] tr:not([data-lexi-oversized-row="1"]) {
            break-inside: avoid-column;
            -webkit-column-break-inside: avoid;
        }
        html body table[data-lexi-fragmentable="1"] tr[data-lexi-oversized-row="1"],
        .lexi-clone table[data-lexi-fragmentable="1"] tr[data-lexi-oversized-row="1"] {
            break-inside: auto !important;
            -webkit-column-break-inside: auto !important;
        }
        p, li, blockquote {
            orphans: 2;
            widows: 2;
        }
        img, svg, video, figure {
            max-width: 100% !important;
            max-height: calc(100vh - 56px) !important;
            height: auto !important;
            object-fit: contain !important;
        }
        """.trimIndent()
    } else {
        """
        html {
            background-color: $bgHex !important;
            color: $textHex !important;
            margin: 0 !important;
            padding: 0 !important;
            box-sizing: border-box !important;
            overflow-x: hidden !important;
            height: auto !important;
            min-height: 0 !important;
            max-height: none !important;
            overflow-y: auto !important;
        }
        body {
            background-color: $bgHex !important;
            color: $textHex !important;
            $rootTypography
            margin: 0 !important;
            padding: 14px ${marginPx}px 64px ${marginPx}px !important;
            box-sizing: border-box !important;
            overflow-x: hidden !important;
            word-wrap: break-word !important;
            overflow-wrap: break-word !important;
            /*
             * Publishers that pin the document to the viewport leave the WebView with no
             * scrollable range: the content overflows the 100%-tall body, the view reports
             * range == extent, the reader arms pull-to-next at the top of the chapter, and a
             * long chapter can never be scrolled. Continuous Flow always sizes the document
             * by its content, whatever the book's stylesheet asks for.
             */
            height: auto !important;
            min-height: 0 !important;
            max-height: none !important;
            overflow-y: auto !important;
        }
        img, svg, video, figure {
            max-width: 100% !important;
            max-height: calc(100vh - 56px) !important;
            height: auto !important;
            object-fit: contain !important;
            display: block;
            margin-left: auto;
            margin-right: auto;
        }
        svg svg {
            max-height: none !important;
        }
        """.trimIndent()
    }

    val typographyOverrideCss = buildString {
        if (settings.usePublisherStyling) {
            // Preserve publisher @font-face, drop caps, tables, ruby, ornamental/accent colors; adapt base surface & text colors cleanly
            if (isDarkEffective || isCustom) {
                append(
                    """
                    body, main, article, section {
                        background-color: transparent !important;
                    }
                    body p, body li, body blockquote, body dd, body dt {
                        color: $textHex;
                        background-color: transparent !important;
                    }
                    body [data-lexi-local-surface="1"] :is(p, li, blockquote, dd, dt, h1, h2, h3, h4, h5, h6) {
                        color: inherit;
                    }
                    """.trimIndent()
                )
            } else {
                append(
                    """
                    body, main, article, section {
                        background-color: transparent !important;
                    }
                    body [data-lexi-local-surface="1"] :is(p, li, blockquote, dd, dt, h1, h2, h3, h4, h5, h6) {
                        color: inherit;
                    }
                    """.trimIndent()
                )
            }
            if (overrideLineSpacing) {
                append(" body p, body li, body blockquote { line-height: $lineHeight !important; } ")
            }
            if (overrideSize) {
                append(" body p, body li, body blockquote { font-size: ${fontSizePx}px !important; } ")
            }
            if (overrideParaSpacing) {
                append(" body p { margin-bottom: $paraSpacing !important; } ")
            }
            if (explicitFontStack != null) {
                // Scope Story font to running prose while preserving publisher headings, code, ruby, and custom glyph/icon spans.
                append(" body, body p, body li, body blockquote, body dd, body dt, body :is(p, li, blockquote, dd, dt) .lexi-s { font-family: $explicitFontStack !important; } ")
            }
            if (explicitAlign != null) {
                append(" body p, body li, body blockquote { text-align: $explicitAlign !important; } ")
            }
        } else {
            val fontCss = explicitFontStack ?: "LexiLiterata, Georgia, serif"
            val alignCss = explicitAlign ?: "left"
            append(
                """
                html, body {
                    font-family: $fontCss !important;
                }
                body p, body div, body span, body li, body blockquote, body dd, body dt, body td, body th,
                body h1, body h2, body h3, body h4, body h5, body h6 {
                    color: inherit !important;
                    background-color: transparent !important;
                    font-family: inherit !important;
                    line-height: inherit !important;
                }
                body p, body li, body blockquote {
                    font-size: ${fontSizePx}px !important;
                    margin-top: 0 !important;
                    margin-bottom: $paraSpacing !important;
                    text-align: $alignCss !important;
                }
                """.trimIndent()
            )
        }
        if (overrideStoryFont && settings.fontFamily == ReaderFontFamily.DYSLEXIA) {
            append(" body p, body li, body blockquote { letter-spacing: 0.03em !important; word-spacing: 0.08em !important; } ")
        }
    }

    val commonCss = """
        *, *::before, *::after {
            -webkit-tap-highlight-color: rgba(0, 0, 0, 0) !important;
            outline: none !important;
        }
        a, img {
            -webkit-touch-callout: none !important;
        }
        body, p, div, span, li, blockquote, h1, h2, h3, h4, h5, h6, td, th, dt, dd {
            -webkit-user-select: text !important;
            user-select: text !important;
        }
        a { color: $linkHex !important; }
        table { border-collapse: collapse; max-width: 100% !important; }
        th, td { border-color: $borderHex; }
        body.lexi-no-select, body.lexi-no-select * {
            -webkit-user-select: none !important;
            user-select: none !important;
            -webkit-touch-callout: none !important;
        }
        ruby { ruby-align: center; }
        rt { font-size: 0.55em; line-height: 1.1; }
        .lexi-s {
            cursor: pointer;
            border-radius: 4px;
        }
        .lexi-s.lexi-active {
            background-color: $hiBgHex !important;
            color: $hiTextHex !important;
        }
        /* The word being spoken, on top of the active sentence. Softer than the
           sentence fill and never opaque, so the glyph shapes stay visible; the
           hairline shadow thickens them slightly without touching font metrics,
           line breaks or text geometry. */
        ::highlight(lexi-tts-word) {
            background-color: $wordTintCss;
            text-shadow: 0 0 0.6px $wordGlowCss;
        }
    """.trimIndent()

    val decor = settings.themeDecor
    val decorCss = buildString {
        if (decor.overridePublisherColors) {
            append("body, main, article, section, body p, body li, body blockquote, body h1, body h2, body h3, body h4, body h5, body h6 { color:$textHex !important; background-color:transparent !important; }")
            // Sentence highlight keeps its own foreground and background; links retain accent.
            append("body .lexi-s:not(.lexi-active) {color:$textHex !important;}")
        }
        if (decor.transparentImages) append("body img,body svg,body figure {background-color:transparent !important;}")
        if (decor.invertImagesInDark && isDarkEffective) append("body img,body svg {filter:invert(1) hue-rotate(180deg);}")
        append(decor.textureCss(isDarkEffective, bgHex, "${EpubParser.ASSET_BASE_URL}__lexi_reader_background/"))
    }
    val annotationCss = ".lexi-s[data-lexi-annotation=UNDERLINE]{text-decoration:underline solid var(--lexi-user-annotation-color)!important;} .lexi-s[data-lexi-annotation=STRIKE]{text-decoration:line-through solid var(--lexi-user-annotation-color)!important;} .lexi-s[data-lexi-annotation=WAVY]{text-decoration:underline wavy var(--lexi-user-annotation-color)!important;}"
    val aidsCss = "[data-lexi-reader-aid=bold] { font-weight:700!important; } [data-lexi-reader-aid=first] { background-color: rgba(220,170,60,0.16); border-radius:2px; }"
    val namedFonts=org.json.JSONArray()
    if(settings.usePublisherStyling && settings.fontFamily==ReaderFontFamily.ORIGINAL && !settings.typography.publisherTypography) {
        settings.publisherFonts.entries().forEachIndexed{i,m->
            val stack=m.font.cssStack("LexiPublisherFont$i") ?: return@forEachIndexed
            namedFonts.put(org.json.JSONObject().put("family",com.example.data.prefs.publisherFamilyKey(m.family)).put("stack",stack))
        }
    }
    val condenseIsPaged = settings.readingMode == ReaderMode.PAGED || (isPaged && !forceScrollMode)
    val effectiveAdvanced = if (usePublisher) typography else typography.copy(publisherTypography = false)
    val compatConfigJson = buildCompatibilityConfigJson(
        bgHex = bgHex,
        textHex = textHex,
        linkHex = linkHex,
        isDark = isDarkEffective,
        usePublisherStyling = settings.usePublisherStyling,
        overridePublisherColors = decor.overridePublisherColors,
        isPaged = condenseIsPaged,
        flowTocMarginLeftPx = margins.left,
        flowTocMarginRightPx = margins.right,
        horizontalForVerticalChapters = settings.horizontalForVerticalChapters
    )
    val fullCss = escapeForJsSingleQuotedString("$rootLayoutCss\n$customScrollMarginCss\n$typographyOverrideCss\n$commonCss\n${effectiveAdvanced.css()}\n${effectiveAdvanced.condenseCss(isPaged = condenseIsPaged)}\n${typography.shadowCss()}\n$decorCss\n$aidsCss\n$annotationCss")
    val typographyConfigJson = buildTypographyAidsConfigJson(settings, effectiveAdvanced)

    return """
        (function(){
          var parent = document.head || document.documentElement;
          if (!parent) return;
          window.__lexiCompatConfig = $compatConfigJson;
          var el = document.getElementById('lexi-theme-style');
          if (!el) {
            el = document.createElement('style');
            el.id = 'lexi-theme-style';
            parent.appendChild(el);
          }
          if (el.textContent !== '$fullCss') el.textContent = '$fullCss';
          if(window.lexiApplyPublisherFonts)window.lexiApplyPublisherFonts($namedFonts);
          var userEl = document.getElementById('lexi-user-css');
          if (userEl && userEl.parentNode === parent) {
            parent.appendChild(userEl);
          }

          // ---- motion -------------------------------------------------------
          // Page turn and chapter transition, ported from the Web Animations
          // approach used by Arcane Codex: animate the compositor, never the
          // layout. No class juggling and no forced reflow, so a 30k-word
          // chapter costs nothing to animate.
          window.__lexiTurnSound = ${if (settings.pageTurnSound) "true" else "false"};

          window.__lexiAnimateRaw = function (el, frames, opts) {
            try {
              if (!el || !el.animate) return;
              el.animate(frames, opts);
            } catch (e) { /* animation is decoration */ }
          };

          // Honours the system "remove animations" setting for movement. A short
          // opacity change is not movement, so the page turn uses the raw call.
          window.__lexiAnimate = function (el, frames, opts) {
            try {
              if (window.matchMedia && window.matchMedia('(prefers-reduced-motion: reduce)').matches) return;
              window.__lexiAnimateRaw(el, frames, opts);
            } catch (e) { /* animation is decoration */ }
          };

          // A negative initial page means "the end of this chapter". Paged mode
          // understood that; scroll mode ignored it, so going back a chapter always
          // opened at its first line.
          // Scroll to a 0..1 position inside the chapter. Used by the mode switch, which
          // carries a reading position across in percentages because a page index and a
          // pixel offset mean nothing to each other.
          window.lexiScrollToFraction = function (fraction) {
            try {
              var f = Math.max(0, Math.min(1, Number(fraction) || 0));
              var vc = window.LexiCompat && window.LexiCompat.vertical;
              if (vc && vc.isActive()) { vc.goToRatio(f, 'instant'); return; }
              var maxScroll = Math.max(
                0,
                (document.documentElement.scrollHeight || document.body.scrollHeight || 0)
                  - (window.innerHeight || 0)
              );
              window.scrollTo(0, Math.round(maxScroll * f));
            } catch (e) {}
          };

          window.lexiScrollToEnd = function () {
            try {
              var vc = window.LexiCompat && window.LexiCompat.vertical;
              if (vc && vc.isActive()) { vc.goToRatio(1, 'instant'); return; }
              window.scrollTo(0, document.body.scrollHeight);
            } catch (e) {}
          };

          window.lexiSuppressSelection = function () {
            try {
              document.body.classList.add('lexi-no-select');
              var sel = window.getSelection ? window.getSelection() : null;
              if (sel && sel.removeAllRanges) sel.removeAllRanges();
            } catch (e) {}
          };
          window.lexiRestoreSelection = function () {
            try { document.body.classList.remove('lexi-no-select'); } catch (e) {}
          };

          window.lexiPageFade = function () {
            var frames = [{ opacity: 0.35 }, { opacity: 1 }];
            var opts = { duration: 180, easing: 'ease-out' };
            // In paged mode the columns live on body and the scroll container is
            // html, so both are faded; whichever one is painting gets the effect.
            window.__lexiAnimateRaw(document.documentElement, frames, opts);
            if (document.body && document.body !== document.documentElement) {
              window.__lexiAnimateRaw(document.body, frames, opts);
            }
          };

          window.lexiChapterIn = function () {
            window.__lexiAnimate(document.body,
              [{ transform: 'translateY(42px)', opacity: 0.25 },
               { transform: 'translateY(0)', opacity: 1 }],
              { duration: 420, easing: 'cubic-bezier(0.16, 1, 0.3, 1)' });
          };

          // Page-turn sound is played natively on committed turns via PageTurnSoundPlayer
          // (avoids WebView AudioContext autoplay suspension and double triggers).
          window.lexiTurnSound = function () {};

          // Wrap the page flip once so every flip gets the fade and the sound,
          // however it was triggered (tap zone, volume key, TTS follow-along).
          if (!window.__lexiFlipWrapped) {
            var originalFlip = window.lexiFlipPage;
            if (typeof originalFlip === 'function') {
              window.__lexiFlipWrapped = true;
              window.lexiFlipPage = function (delta) {
                window.lexiTurnSound();
                window.lexiPageFade();
                return originalFlip(delta);
              };
            }
          }

          // Styling is not a navigation event. The scroll host explicitly requests the
          // entry effect for a loaded document; the paged engine owns its own transforms.
        })();
    """.trimIndent() + "\nwindow.__lexiTypographyConfig = $typographyConfigJson;\nif (window.lexiApplyTypographyAids && document.body) { window.lexiApplyTypographyAids(document.body, window.__lexiTypographyConfig); }"
}

internal fun buildTypographyAidsConfigJson(
    settings: ReaderSettings,
    effectiveAdvanced: com.example.data.prefs.ReaderTypographySettings =
        if (settings.usePublisherStyling) settings.typography else settings.typography.copy(publisherTypography = false)
): String {
    val dropMode = if (effectiveAdvanced.effectiveOverride(com.example.data.prefs.TypographyOverrideField.DROP_CAP)) {
        effectiveAdvanced.dropCapMode.name
    } else {
        com.example.data.prefs.DropCapMode.ORIGINAL.name
    }
    val indentEm = effectiveAdvanced.effectiveFirstLineIndentEm()
    val hangOn = effectiveAdvanced.effectiveOverride(com.example.data.prefs.TypographyOverrideField.HANGING_PUNCTUATION) &&
        effectiveAdvanced.hangingPunctuation
    val condensePct = if (effectiveAdvanced.effectiveOverride(com.example.data.prefs.TypographyOverrideField.CONDENSE)) {
        effectiveAdvanced.layout.condense.coerceIn(75, 125)
    } else {
        100
    }
    return JSONObject().apply {
        put("usePublisherStyling", settings.usePublisherStyling)
        put("dropCapMode", dropMode)
        put("indentEm", indentEm?.toDouble() ?: JSONObject.NULL)
        put("hangingPunctuation", hangOn)
        put("condensePct", condensePct)
    }.toString()
}

/**
 * Computes a Continuous Flow scroll step in CSS pixels from the unobscured viewport height
 * minus ~1.5 lines of overlap (clamped safely so short or tall viewports stay comfortable).
 */
internal fun computeFlowScrollStepCssPx(viewportCssPx: Double, lineHeightCssPx: Double): Int {
    if (!viewportCssPx.isFinite() || viewportCssPx <= 0.0) return 0
    val safeLine = if (lineHeightCssPx.isFinite() && lineHeightCssPx > 0.0) lineHeightCssPx else 24.0
    val overlap = (safeLine * 1.5).coerceIn(16.0, viewportCssPx * 0.25)
    return (viewportCssPx - overlap).coerceAtLeast(viewportCssPx * 0.5).coerceAtLeast(1.0).toInt()
}

internal fun buildFlowVolumeScrollJs(direction: Int): String {
    val dir = if (direction >= 0) 1 else -1
    return """
        (function(){
          var vc = window.LexiCompat && window.LexiCompat.vertical;
          if (vc && vc.isActive()) {
            var plan = vc.step($dir);
            if (plan && plan.atBoundary && plan.boundaryDir > 0 && window.LexiBridge && window.LexiBridge.onPageBoundaryReached) {
              window.LexiBridge.onPageBoundaryReached(1);
            }
            return;
          }
          var vh = window.innerHeight || document.documentElement.clientHeight || 0;
          if (vh <= 0) return;
          var sample = document.querySelector('body p, body li, body blockquote, body div') || document.body;
          var lh = 24;
          try {
            var cs = sample && window.getComputedStyle ? window.getComputedStyle(sample) : null;
            var parsed = cs ? parseFloat(cs.lineHeight) : NaN;
            if (isFinite(parsed) && parsed > 0) {
              lh = parsed;
            } else if (cs) {
              var fs = parseFloat(cs.fontSize);
              if (isFinite(fs) && fs > 0) lh = fs * 1.45;
            }
          } catch (e) {}
          var overlap = Math.max(16, Math.min(vh * 0.25, lh * 1.5));
          var step = Math.max(1, Math.round(Math.max(vh * 0.5, vh - overlap)));
          var maxScroll = Math.max(0, (document.documentElement.scrollHeight || document.body.scrollHeight || 0) - vh);
          var cur = window.scrollY || window.pageYOffset || document.documentElement.scrollTop || 0;
          var target = Math.max(0, Math.min(maxScroll, cur + ($dir * step)));
          if (Math.abs(target - cur) > 1) {
            window.scrollTo({ top: target, behavior: 'smooth' });
          }
        })();
    """.trimIndent()
}

/** The token belongs to the render copy only; persisted payloads and sentence IDs are unchanged. */
internal fun stampReaderChapterDocument(html: String, token: Long): String {
    val meta = "<meta name=\"lexi-chapter-load\" content=\"$token\">"
    val head = Regex("<head(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE).find(html)
    if (head != null) {
        val at = head.range.last + 1
        return html.substring(0, at) + meta + html.substring(at)
    }
    // EpubParser's empty/error document has html and body but no head.
    val root = Regex("<html(?:\\s[^>]*)?>", RegexOption.IGNORE_CASE).find(html)
    if (root != null) {
        val at = root.range.last + 1
        return html.substring(0, at) + "<head>$meta</head>" + html.substring(at)
    }
    return "<head>$meta</head>$html"
}

internal fun buildChapterReadyProbe(): String =
    """
        (function(){
          if (document.readyState !== 'complete') return null;
          var marker = document.head && document.head.querySelector('meta[name="lexi-chapter-load"]');
          return marker ? marker.content : null;
        })();
    """.trimIndent()

/** Find the first actual visible line, not a sentence guessed from chapter ratio. */
internal fun buildVisibleFlowSentenceProbe(): String = """
    (function(){
      var vc = window.LexiCompat && window.LexiCompat.vertical;
      if (vc && vc.isActive()) return vc.getVisibleSentenceIndex();
      var nodes = document.querySelectorAll('.lexi-s[data-idx]');
      for (var i=0; i<nodes.length; i++) {
        var rects = nodes[i].getClientRects();
        for (var j=0; j<rects.length; j++) {
          var r=rects[j];
          if(r.bottom>0 && r.top<window.innerHeight && r.right>0 && r.left<window.innerWidth && r.bottom>r.top && r.right>r.left)
            return parseInt(nodes[i].getAttribute('data-idx'),10);
        }
      }
      return -1;
    })();
""".trimIndent()

internal fun buildFlowHandoffPositionScript(sentence: Int?, ratio: Float?, followingSpeech: Boolean): String {
    if (sentence == null || followingSpeech) return ""
    val fallback = ratio?.coerceIn(0f,1f) ?: 0f
    return """
        (function(){
          var vc = window.LexiCompat && window.LexiCompat.vertical;
          if (vc && vc.isActive()) {
            if ($sentence >= 0 && vc.revealSentence($sentence, 'instant')) return;
            vc.goToRatio($fallback, 'instant');
            return;
          }
          var node = $sentence >= 0 && document.querySelector('.lexi-s[data-idx="' + $sentence + '"]');
          if (node) node.scrollIntoView({block:'start',behavior:'instant'});
          else window.scrollTo({top:Math.max(0,document.documentElement.scrollHeight-window.innerHeight)*$fallback,behavior:'instant'});
        })();
    """.trimIndent()
}

/** Match the existing live-follow destination before the first visible frame. */
internal fun buildFlowSpeechHandoffPositionScript(sentence: Int, fraction: Float): String {
    val anchor = fraction.coerceIn(0f, 1f)
    return """
        (function(){
          var vc = window.LexiCompat && window.LexiCompat.vertical;
          if (vc && vc.isActive()) { vc.revealSentence($sentence, 'instant'); return; }
          var el=document.querySelector('.lexi-s[data-idx="' + $sentence + '"]');
          if(!el)return;
          var r=el.getBoundingClientRect();
          var t=window.pageYOffset+r.top-(window.innerHeight*$anchor)+(r.height/2);
          window.scrollTo({top:Math.max(0,t),behavior:'instant'});
        })();
    """.trimIndent()
}

/** One non-animated destination, evaluated only after the incoming fonts settle. */
internal fun buildScrollChapterPositionScript(
    initialPage: Int,
    anchor: String?,
    activeSentence: Int,
    restoreY: Int,
    paged: Boolean,
    restoreRatio: Float? = null
): String {
    val anchorJson = anchor?.let { JSONObject.quote(it) } ?: "null"
    val validRatio = restoreRatio?.takeIf { it.isFinite() && it > 0f }?.coerceIn(0f, 1f)
    val ratioLiteral = validRatio?.toString() ?: "null"
    return """
        (function(){
          window.__lexiPagedMode = $paged;
          if (window.lexiRecalcPagination) window.lexiRecalcPagination($initialPage);
          if ($paged) return;
          var vc = window.LexiCompat && window.LexiCompat.vertical;
          if (vc && vc.isActive()) {
            // Anchor-first restoration on LOGICAL_SCROLLER_X; never apply scrollY to scrollLeft.
            var vId = $anchorJson;
            if ($initialPage < 0) { vc.goToRatio(1, 'instant'); return; }
            var vAnchor = vId && (document.getElementById(vId) || (document.getElementsByName && document.getElementsByName(vId)[0]));
            if (vAnchor) { vc.scrollToElement(vAnchor, 'start', 'instant'); return; }
            if ($activeSentence >= 0) {
              if (window.lexiHighlightSentence) window.lexiHighlightSentence($activeSentence, false);
              if (vc.revealSentence($activeSentence, 'instant')) return;
            }
            var vRatio = $ratioLiteral;
            if (vRatio !== null && vRatio > 0) { vc.goToRatio(vRatio, 'instant'); return; }
            vc.goToLogicalPos(0, 'instant');
            return;
          }
          // Never paint the start of a chapter before restoring its end.
          window.scrollTo({top: 0, behavior: 'instant'});
          if ($initialPage < 0) window.scrollTo({top: document.documentElement.scrollHeight, behavior: 'instant'});
          var id = $anchorJson;
          var a = id && (document.getElementById(id) || (document.getElementsByName && document.getElementsByName(id)[0]));
          if (a) a.scrollIntoView({behavior:'instant', block:'start'});
          if ($activeSentence >= 0) {
            if (window.lexiHighlightSentence) window.lexiHighlightSentence($activeSentence, false);
            var sentence = document.querySelector('.lexi-s[data-idx="' + $activeSentence + '"]');
            if (sentence) sentence.scrollIntoView({behavior:'instant', block:'center'});
          }
          if ($restoreY > 0) window.scrollTo({top: $restoreY / (window.devicePixelRatio || 1), behavior:'instant'});
        })();
    """.trimIndent()
}

internal fun buildChapterEntryAnimationScript(): String =
    """
        (function(){
          if (window.__lexiPagedMode || window.__lexiChapterEntryPlayed ||
              typeof window.lexiChapterIn !== 'function') return;
          window.__lexiChapterEntryPlayed = true;
          window.lexiChapterIn();
        })();
    """.trimIndent()

internal fun buildUserCustomCssScript(customCss: String): String {
    val escaped = escapeForJsSingleQuotedString(customCss.trim())
    return """
        (function(){
          var parent = document.head || document.documentElement;
          if (!parent) return;
          var el = document.getElementById('lexi-user-css');
          if (!el) {
            el = document.createElement('style');
            el.id = 'lexi-user-css';
          }
          if (el.textContent !== '$escaped') el.textContent = '$escaped';
          parent.appendChild(el);
        })();
    """.trimIndent()
}

internal fun isVerticalPullGesture(dx: Float, dy: Float, minVerticalPx: Float = 24f): Boolean =
    abs(dy) > minVerticalPx && abs(dy) > abs(dx) * 1.15f

internal fun buildCompatibilityConfigJson(
    bgHex: String,
    textHex: String,
    linkHex: String,
    isDark: Boolean,
    usePublisherStyling: Boolean,
    overridePublisherColors: Boolean,
    isPaged: Boolean,
    flowTocMarginLeftPx: Int = 20,
    flowTocMarginRightPx: Int = 20,
    horizontalForVerticalChapters: Boolean = true
): String = JSONObject()
    .put("bgHex", bgHex)
    .put("textHex", textHex)
    .put("linkHex", linkHex)
    .put("isDark", isDark)
    .put("usePublisherStyling", usePublisherStyling)
    .put("overridePublisherColors", overridePublisherColors)
    .put("isPaged", isPaged)
    .put("flowTocMarginLeftPx", flowTocMarginLeftPx)
    .put("flowTocMarginRightPx", flowTocMarginRightPx)
    .put("horizontalForVerticalChapters", horizontalForVerticalChapters)
    .toString()
