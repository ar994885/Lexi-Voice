package com.example.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.SystemClock
import android.util.Log
import android.view.ActionMode
import android.view.MotionEvent
import android.view.ViewGroup
import android.view.ViewConfiguration
import android.webkit.JavascriptInterface
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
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
import androidx.webkit.WebSettingsCompat
import androidx.webkit.WebViewFeature
import com.example.R
import com.example.data.db.BookmarkEntity
import com.example.data.db.PronunciationRuleEntity
import com.example.data.prefs.PageTurnStyle
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.typographyDiffersFrom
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
import java.util.zip.ZipFile

private class PagedEpubZipHolder(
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

/**
 * Dedicated WebView subclass for the paged surface.
 * Unlike continuous-scroll mode, touch gestures are delegated directly to
 * `paged-engine.js` so 60fps interactive page curl / slide / cover / shift / fade
 * drag physics, velocity flings, and angle-biased text selection work natively in JS.
 */
private data class PagedPageState(val page: Int, val total: Int, val savedRatio: Float, val visibleSentence: Int)

private class PagedWebView(context: Context) : WebView(context) {
    var isDestroyedOrDead: Boolean = false
    var chapterLoadToken = 0L
    var presentedChapterToken = 0L
    var pendingPageState: PagedPageState? = null
    var pendingAxisState: ReaderAxisState? = null
    var pendingLogicalState: LogicalScrollState? = null
    var isLogicalScrollerX: Boolean = false
    var logicalAxis: ReaderDocumentAxis = ReaderDocumentAxis.HORIZONTAL_LTR
    var lastNaturalAxis: ReaderDocumentAxis = ReaderDocumentAxis.HORIZONTAL_LTR
    var lastHorizontalOverrideActive: Boolean = false
    var lastIsFixedLayout: Boolean = false
    var logicalScrollState: LogicalScrollState? = null
    var hasPrevChapter: Boolean = false
    var hasNextChapter: Boolean = false
    var onPullStateChanged: ((ChapterPullDirection, Float) -> Unit)? = null
    var onPullTriggered: ((ChapterPullDirection) -> Unit)? = null
    var appliedReaderSettings: ReaderSettings? = null
    var appliedChapterEdges: Pair<Boolean, Boolean>? = null
    var activeActionMode: ActionMode? = null
        private set
    var hasActiveJsSelection: Boolean = false
    var gestureControls: ReaderGestureControls? = null
    private val readerGestureHandler=ReaderGestureHandler()
    private val nativeTapTracker = PagedTapTracker()
    private val verticalEdgePull = VerticalEdgePullController()
    private val tapSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val horizontalPullThresholdPx by lazy { 84f * resources.displayMetrics.density }

    private var verticalTouchGeneration = 0L
    private var logicalTouchStartX = 0f
    private var logicalTouchStartY = 0f
    private var logicalUserScrollReported = false
    var onLogicalUserScrollStarted: (() -> Unit)? = null

    // Single-owner native horizontal paged turn tracking (disabled on LOGICAL_SCROLLER_X)
    var nativeTurnController: NativePageTurnController? = null
    var onNativeHorizontalDragTurn: ((TurnDirection, Float) -> Boolean)? = null
    private var pagedTouchStartX = 0f
    private var pagedTouchStartY = 0f
    private var pagedTouchStartT = 0L
    private var pagedLastX = 0f
    private var pagedLastT = 0L
    private var pagedVelocityX = 0f
    private var pagedNativeDragState = 0 // 0=pending, 1=nativeDragging, 2=delegated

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
        if (token == 0L || token != presentedChapterToken || isDestroyedOrDead) return
        val delta = if (direction == ChapterPullDirection.PREV) -1 else 1
        // One live boundary check per committed gesture, never per MOVE.
        val js = "!!(window.LexiVerticalScroller && window.LexiVerticalScroller.canCrossBoundary($delta, '$token'))"
        runCatching {
            evaluateJavascript(js) { result ->
                if (result == "true" && generation == verticalTouchGeneration &&
                    token == chapterLoadToken && token == presentedChapterToken &&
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

        val selectionActive = activeActionMode != null || hasActiveJsSelection
        val gestureConsumed = readerGestureHandler.handle(this,event,gestureControls,selectionActive || verticalEdgePull.activePull != ChapterPullDirection.NONE) {
            val cancel=MotionEvent.obtain(event).apply{action=MotionEvent.ACTION_CANCEL}
            super.onTouchEvent(cancel)
            cancel.recycle()
            clearVerticalPull()
        }
        val blocked = selectionActive || gestureConsumed
        if (blocked || event.pointerCount != 1) {
            nativeTapTracker.cancel(event.eventTime)
            clearVerticalPull()
            if (pagedNativeDragState == 1) {
                nativeTurnController?.cancelInteractiveDrag()
                pagedNativeDragState = 0
                return true
            }
            pagedNativeDragState = 2
        } else {
            if (isLogicalScrollerX) {
                pagedNativeDragState = 0
                val state = logicalScrollState
                val (atStart, atEnd) = verticalPullEdges(state?.logicalPos, state?.logicalMax)
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        logicalTouchStartX = event.rawX
                        logicalTouchStartY = event.rawY
                        logicalUserScrollReported = false
                        verticalEdgePull.onDown(event.rawX, event.rawY, atStart, atEnd)
                    }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = kotlin.math.abs(event.rawX - logicalTouchStartX)
                        val dy = kotlin.math.abs(event.rawY - logicalTouchStartY)
                        if (!logicalUserScrollReported && dx > tapSlop && dx > dy * 1.15f) {
                            logicalUserScrollReported = true
                            onLogicalUserScrollStarted?.invoke()
                        }
                        val pull = verticalEdgePull.onMove(
                            rawX = event.rawX,
                            rawY = event.rawY,
                            axis = logicalAxis,
                            atStart = atStart,
                            atEnd = atEnd,
                            hasPrevChapter = hasPrevChapter,
                            triggerThresholdPx = horizontalPullThresholdPx,
                            armSlopPx = tapSlop.coerceAtLeast(1f)
                        )
                        if (pull.armedNow) {
                            nativeTapTracker.cancel(event.eventTime)
                            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                            super.onTouchEvent(cancel)
                            cancel.recycle()
                            runCatching {
                                evaluateJavascript("window.lexiSuppressSelection && window.lexiSuppressSelection();", null)
                            }
                        }
                        if (pull.stateChanged) {
                            onPullStateChanged?.invoke(pull.activeDirection, pull.progress)
                        }
                        if (pull.consume) return true
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        val pull = verticalEdgePull.onUpOrCancel(event.actionMasked == MotionEvent.ACTION_UP, event.rawX)
                        if (pull.stateChanged || pull.triggered != ChapterPullDirection.NONE) {
                            runCatching {
                                evaluateJavascript("window.lexiRestoreSelection && window.lexiRestoreSelection();", null)
                            }
                            onPullStateChanged?.invoke(ChapterPullDirection.NONE, 0f)
                        }
                        if (pull.triggered != ChapterPullDirection.NONE) {
                            nativeTapTracker.cancel(event.eventTime)
                            confirmVerticalPull(pull.triggered)
                            return true
                        }
                        if (pull.consume) {
                            nativeTapTracker.cancel(event.eventTime)
                            return true
                        }
                    }
                }
            } else {
                clearVerticalPull()
                val controller = nativeTurnController
                if (controller != null && chapterLoadToken != 0L && chapterLoadToken == presentedChapterToken) {
                    when (event.actionMasked) {
                        MotionEvent.ACTION_DOWN -> {
                            pagedTouchStartX = event.rawX
                            pagedTouchStartY = event.rawY
                            pagedTouchStartT = event.eventTime
                            pagedLastX = event.rawX
                            pagedLastT = event.eventTime
                            pagedVelocityX = 0f
                            pagedNativeDragState = if (controller.isBusy) 2 else 0
                        }
                        MotionEvent.ACTION_MOVE -> {
                            val dt = (event.eventTime - pagedLastT).coerceAtLeast(1L).toFloat()
                            val instV = (event.rawX - pagedLastX) / dt
                            pagedVelocityX = if (pagedVelocityX == 0f) instV else (instV * 0.6f + pagedVelocityX * 0.4f)
                            pagedLastX = event.rawX
                            pagedLastT = event.eventTime
                            val dx = event.rawX - pagedTouchStartX
                            val dy = event.rawY - pagedTouchStartY
                            if (pagedNativeDragState == 1) {
                                controller.updateInteractiveDrag(dx, event.y, width, height)
                                return true
                            }
                            if (pagedNativeDragState == 0) {
                                val absDx = kotlin.math.abs(dx)
                                val absDy = kotlin.math.abs(dy)
                                if (absDx >= tapSlop || absDy >= tapSlop) {
                                    if (event.eventTime - pagedTouchStartT > ViewConfiguration.getLongPressTimeout().toLong()) {
                                        pagedNativeDragState = 2 // hand off to text selection
                                    } else if (absDy > absDx * 1.15f) {
                                        pagedNativeDragState = 2 // vertical swipe
                                    } else {
                                        val isRtl = logicalAxis.isRtl
                                        val dir = if (isRtl) {
                                            if (dx > 0f) TurnDirection.NEXT else TurnDirection.PREV
                                        } else {
                                            if (dx < 0f) TurnDirection.NEXT else TurnDirection.PREV
                                        }
                                        val fingerY = (event.y / height.coerceAtLeast(1)).coerceIn(0.05f, 0.95f)
                                        val accepted = onNativeHorizontalDragTurn?.invoke(dir, fingerY) == true
                                        if (accepted) {
                                            pagedNativeDragState = 1
                                            nativeTapTracker.cancel(event.eventTime)
                                            val cancel = MotionEvent.obtain(event).apply { action = MotionEvent.ACTION_CANCEL }
                                            super.onTouchEvent(cancel)
                                            cancel.recycle()
                                            controller.updateInteractiveDrag(dx, event.y, width, height)
                                            return true
                                        } else {
                                            pagedNativeDragState = 2
                                        }
                                    }
                                }
                            }
                        }
                        MotionEvent.ACTION_UP -> {
                            if (pagedNativeDragState == 1) {
                                nativeTapTracker.cancel(event.eventTime)
                                controller.finishInteractiveDrag(pagedVelocityX, resources.displayMetrics.density)
                                pagedNativeDragState = 0
                                return true
                            }
                            pagedNativeDragState = 0
                        }
                        MotionEvent.ACTION_CANCEL -> {
                            if (pagedNativeDragState == 1) {
                                nativeTapTracker.cancel(event.eventTime)
                                controller.cancelInteractiveDrag()
                                pagedNativeDragState = 0
                                return true
                            }
                            pagedNativeDragState = 0
                        }
                    }
                }
            }
            when (event.actionMasked) {
                MotionEvent.ACTION_DOWN -> nativeTapTracker.down(event.x,event.y,width,height,event.eventTime,false)
                MotionEvent.ACTION_MOVE -> nativeTapTracker.move(event.x,event.y,event.eventTime,tapSlop,false)
                MotionEvent.ACTION_UP -> nativeTapTracker.up(event.x,event.y,width,height,event.eventTime,
                    tapSlop,ViewConfiguration.getLongPressTimeout().toLong(),false)
                MotionEvent.ACTION_CANCEL, MotionEvent.ACTION_POINTER_DOWN, MotionEvent.ACTION_POINTER_UP ->
                    nativeTapTracker.cancel(event.eventTime)
            }
        }
        if (gestureConsumed) return true
        return super.onTouchEvent(event)
    }

    fun consumeNativeTapZone(): Int? {
        if (activeActionMode != null || hasActiveJsSelection) {
            nativeTapTracker.cancel(SystemClock.uptimeMillis())
            return null
        }
        return nativeTapTracker.consume(SystemClock.uptimeMillis())
    }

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
                // Keep system FloatingToolbar off-screen so only Compose Selection Pill is shown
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

    override fun onSizeChanged(w: Int, h: Int, ow: Int, oh: Int) {
        super.onSizeChanged(w, h, ow, oh)
        if (!isDestroyedOrDead && isAttachedToWindow && (w != ow || h != oh) && w > 0 && h > 0) {
            nativeTapTracker.cancel(SystemClock.uptimeMillis())
            pagedNativeDragState = 0
            val tc = nativeTurnController
            if (tc != null && tc.hasPendingOrActiveTurn && !tc.isWaitingForChapterSurface) {
                tc.interrupt(EffectiveTurnReason.RESIZED_OR_ROTATED)
            }
            post {
                if (!isDestroyedOrDead && isAttachedToWindow) {
                    evaluateJavascript("window.LexiPaged && window.LexiPaged.recalc();", null)
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        nativeTapTracker.cancel(SystemClock.uptimeMillis())
        activeActionMode = null
        super.onDetachedFromWindow()
    }
}

private fun destroyPagedWebViewSafely(wv: PagedWebView) {
    wv.gestureControls=null
    wv.onPullStateChanged = null
    wv.onPullTriggered = null
    wv.onLogicalUserScrollStarted = null
    wv.nativeTurnController = null
    wv.onNativeHorizontalDragTurn = null
    if (wv.isDestroyedOrDead) {
        runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
        return
    }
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

private class PagedJsBridge(
    private val isAliveProvider: () -> Boolean,
    private val enableSentenceTapProvider: () -> Boolean,
    private val onSentenceTappedCallback: (Int) -> Unit,
    private val onTextSelectedCallback: (TextSelectionRectInfo) -> Unit,
    private val onPagedPositionChangedCallback: (PagedPageState, Long) -> Unit,
    private val onUserPageNavigationCallback: () -> Unit,
    private val onPageBoundaryReachedCallback: (Int, Int?) -> Unit,
    private val onCenterTappedCallback: () -> Unit,
    private val onPagedSurfaceTappedCallback: () -> Unit,
    private val onPageTurnCommittedCallback: () -> Unit,
    private val onExternalLinkClickedCallback: (String) -> Unit,
    private val onInternalLinkClickedCallback: (String) -> Unit,
    private val onFootnoteLinkClickedCallback: (String) -> Unit,
    private val onFootnoteBacklinkClickedCallback: (String) -> Unit,
    private val onHighlightTappedCallback: (Long) -> Unit,
    private val onActiveSentenceCenterYCallback: (Float) -> Unit,
    private val onRendererAxisChangedCallback: (String, String, Long) -> Unit,
    private val onChapterAxisInfoCallback: (String, String, Boolean, Boolean, Long) -> Unit = { _, _, _, _, _ -> },
    private val onLogicalScrollChangedCallback: (LogicalScrollState, Long) -> Unit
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
    fun onPagedPositionChanged(currentPage: Int, totalPages: Int, savedRatio: Double, visibleSentence: Int, documentToken: String) {
        if (!isAliveProvider() || totalPages < 1 || currentPage !in 0 until totalPages || !savedRatio.isFinite()) return
        val token = documentToken.toLongOrNull() ?: return
        onPagedPositionChangedCallback(PagedPageState(currentPage, totalPages, savedRatio.toFloat().coerceIn(0f, 1f), visibleSentence), token)
    }

    @JavascriptInterface
    fun onUserPageNavigation() {
        if (isAliveProvider()) onUserPageNavigationCallback()
    }

    @JavascriptInterface
    fun onPageBoundaryReached(direction: Int) {
        if (!isAliveProvider()) return
        onPageBoundaryReachedCallback(direction, null)
    }

    @JavascriptInterface
    fun onChapterBoundaryRequested(direction: Int, sequence: Int) {
        if (!isAliveProvider()) return
        onPageBoundaryReachedCallback(direction, sequence)
    }

    @JavascriptInterface
    fun onCenterTapped() {
        if (!isAliveProvider()) return
        onCenterTappedCallback()
    }
    @JavascriptInterface
    fun onPagedSurfaceTapped() {
        if (isAliveProvider()) onPagedSurfaceTappedCallback()
    }
    @JavascriptInterface
    fun onPageTurnCommitted() {
        if(isAliveProvider())onPageTurnCommittedCallback()
    }

    @JavascriptInterface
    fun onExternalLinkClicked(url: String) {
        if (!isAliveProvider()) return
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
    fun onActiveSentenceCenterY(fraction: Float) {
        if (!isAliveProvider()) return
        if (fraction.isFinite()) {
            onActiveSentenceCenterYCallback(fraction.coerceIn(0.08f, 0.92f))
        }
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
        // PagedReader receives authoritative position updates through onPagedPositionChanged.
        // Keep this handler present so JS bridge calls never fail silently if invoked directly.
        if (axis.isNotBlank() && originMode.isNotBlank()) {
            onRendererAxisChangedCallback(axis, EffectiveReaderRenderer.LOGICAL_SCROLLER_X.jsName, token)
        }
        onLogicalScrollChangedCallback(
            LogicalScrollState(
                logicalPos = logicalPos.coerceAtLeast(0),
                logicalMax = logicalMax.coerceAtLeast(0),
                ratio = ratio.toFloat().coerceIn(0f, 1f),
                page = page.coerceAtLeast(0),
                total = total,
                axis = axis,
                originMode = originMode
            ),
            token
        )
    }
}

/**
 * Isolated the paged reader Interactive Paged Reader surface driven exclusively by `paged-engine.js`.
 *
 * Mounted ONLY when `readerSettings.readingMode == ReaderMode.PAGED`.
 * Continuous Scroll (`EpubWebView`) remains 100% untouched.
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun PagedReader(
    fileKey: String,
    isDirectPath: Boolean,
    chapterPayload: EpubParser.WebChapterPayload,
    prevChapterPayload: EpubParser.WebChapterPayload? = null,
    nextChapterPayload: EpubParser.WebChapterPayload? = null,
    readerSettings: ReaderSettings,
    activeSentenceIndex: Int,
    hasPrevChapter: Boolean,
    hasNextChapter: Boolean,
    chapterHighlights: List<BookmarkEntity> = emptyList(),
    anchoredTerms: List<PronunciationRuleEntity> = emptyList(),
    enableSentenceTap: Boolean = false,
    onSentenceTapped: (Int) -> Unit = {},
    onPrevChapterRequested: () -> Boolean,
    onNextChapterRequested: () -> Boolean,
    onEndOfBookReached: () -> Unit = {},
    onTextSelectedWithSentence: (String, Int) -> Unit = { _, _ -> },
    onTextSelectedWithRect: (TextSelectionRectInfo) -> Unit = {},
    initialPageOnLoad: Int = 0,
    initialProgressRatio: Float? = null,
    initialAnchorOnLoad: String? = null,
    targetPageTrigger: Pair<Int, Long>? = null,
    pageFlipTrigger: Pair<Int, Long>? = null,
    ratioJumpTrigger: Pair<Float, Long>? = null,
    webActionTrigger: Pair<String, Long>? = null,
    targetAnchorTrigger: Pair<String, Long>? = null,
    onPageStateChanged: (currentPage: Int, totalPages: Int) -> Unit = { _, _ -> },
    onProgressRatioChanged: (Float) -> Unit = {},
    onVisibleSentenceChanged: (Int) -> Unit = {},
    onUserPageNavigation: () -> Unit = {},
    followSpeech: Boolean = false,
    jumpToHighlightedSentence: Boolean = false,
    onActiveSentenceCenterY: (Float) -> Unit = {},
    onCenterTapped: () -> Unit = {},
    gestureControls: ReaderGestureControls? = null,
    onTapZone: ((Int)->Unit)? = null,
    onPageTurnHaptic: () -> Unit = {},
    onPageTurnSound: () -> Unit = {},
    onExternalLinkClicked: (String) -> Unit = {},
    onInternalLinkClicked: (String) -> Unit = {},
    onFootnoteLinkClicked: (String) -> Unit = {},
    onFootnoteBacklinkClicked: (String) -> Unit = {},
    onHighlightTapped: (Long) -> Unit = {},
    /** The word being spoken, painted over the sentence highlight. See EpubWebView. */
    wordPaint: com.example.tts.WordPaintFrame? = null,
    modifier: Modifier = Modifier,
    onDocumentPresented: () -> Unit = {},
    captureHandoffAnchor: Boolean = false,
    onHandoffAnchorCaptured: (Int) -> Unit = {},
    initialHandoffSentence: Int? = null,
    initialHandoffRatio: Float? = null,
    onAxisStateChanged: (ReaderAxisState) -> Unit = {},
    onPullProgress: (ChapterPullDirection, Float) -> Unit = { _, _ -> },
    onTurnTelemetry: (TurnTelemetryRecord) -> Unit = {},
    onTurnCapturePhaseChanged: (Boolean) -> Unit = {},
    onChapterSurfaceEvent: ((ChapterSurfaceEvent) -> Unit)? = null,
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

    val pagedEngineScriptText = remember(context) {
        runCatching {
            context.assets.open("paged-engine.js").bufferedReader(StandardCharsets.UTF_8).use { it.readText() }
        }.getOrDefault("")
    }

    var zipHolder by remember(fileKey, isDirectPath) { mutableStateOf<PagedEpubZipHolder?>(null) }
    var zipOpenCompleted by remember(fileKey, isDirectPath) { mutableStateOf(fileKey.isBlank()) }
    var webViewRef by remember { mutableStateOf<PagedWebView?>(null) }
    var surfaceRef by remember { mutableStateOf<ReaderChapterSurface<PagedWebView>?>(null) }
    var turnControllerRef by remember { mutableStateOf<NativePageTurnController?>(null) }
    var lastLoadedKey by remember { mutableStateOf("") }
    var pageLoadedKey by remember { mutableStateOf("") }
    var renderGeneration by remember { mutableIntStateOf(0) }
    var consecutiveRendererFailures by remember { mutableIntStateOf(0) }

    val latestEnableSentenceTap by rememberUpdatedState(enableSentenceTap)
    val latestOnSentenceTapped by rememberUpdatedState(onSentenceTapped)
    val latestOnPrevChapter by rememberUpdatedState(onPrevChapterRequested)
    val latestOnNextChapter by rememberUpdatedState(onNextChapterRequested)
    val latestOnEndOfBook by rememberUpdatedState(onEndOfBookReached)
    val latestOnTextSelected by rememberUpdatedState(onTextSelectedWithSentence)
    val latestOnTextSelectedRect by rememberUpdatedState(onTextSelectedWithRect)
    val latestOnPageStateChanged by rememberUpdatedState(onPageStateChanged)
    val latestOnProgressRatioChanged by rememberUpdatedState(onProgressRatioChanged)
    val latestOnVisibleSentenceChanged by rememberUpdatedState(onVisibleSentenceChanged)
    val latestOnDocumentPresented by rememberUpdatedState(onDocumentPresented)
    val latestCaptureHandoffAnchor by rememberUpdatedState(captureHandoffAnchor)
    val latestOnHandoffAnchorCaptured by rememberUpdatedState(onHandoffAnchorCaptured)
    val latestInitialHandoffSentence by rememberUpdatedState(initialHandoffSentence)
    val latestInitialHandoffRatio by rememberUpdatedState(initialHandoffRatio)
    val latestOnAxisStateChanged by rememberUpdatedState(onAxisStateChanged)
    val latestOnPullProgress by rememberUpdatedState(onPullProgress)
    val latestOnTurnTelemetry by rememberUpdatedState(onTurnTelemetry)
    val latestOnTurnCapturePhaseChanged by rememberUpdatedState(onTurnCapturePhaseChanged)
    val latestOnChapterSurfaceEvent by rememberUpdatedState(onChapterSurfaceEvent)
    val latestOnUserPageNavigation by rememberUpdatedState(onUserPageNavigation)
    val latestFollowSpeech by rememberUpdatedState(followSpeech)
    val latestJumpToHighlight by rememberUpdatedState(jumpToHighlightedSentence)
    val latestOnActiveSentenceCenterY by rememberUpdatedState(onActiveSentenceCenterY)
    val latestOnCenterTapped by rememberUpdatedState(onCenterTapped)
    val latestTapZone by rememberUpdatedState(onTapZone)
    val latestPageTurnHaptic by rememberUpdatedState(onPageTurnHaptic)
    val latestPageTurnSound by rememberUpdatedState(onPageTurnSound)
    val latestOnExternalLink by rememberUpdatedState(onExternalLinkClicked)
    val latestOnInternalLink by rememberUpdatedState(onInternalLinkClicked)
    val latestOnFootnoteLink by rememberUpdatedState(onFootnoteLinkClicked)
    val latestOnFootnoteBacklink by rememberUpdatedState(onFootnoteBacklinkClicked)
    val latestOnHighlightTapped by rememberUpdatedState(onHighlightTapped)
    val latestSettings by rememberUpdatedState(readerSettings)
    val latestActiveSentence by rememberUpdatedState(activeSentenceIndex)
    val latestInitialPage by rememberUpdatedState(initialPageOnLoad)
    val latestInitialRatio by rememberUpdatedState(initialProgressRatio)
    val latestInitialAnchor by rememberUpdatedState(initialAnchorOnLoad)
    val latestHasPrevChapter by rememberUpdatedState(hasPrevChapter)
    val latestHasNextChapter by rememberUpdatedState(hasNextChapter)
    val latestPrevPayload by rememberUpdatedState(prevChapterPayload)
    val latestNextPayload by rememberUpdatedState(nextChapterPayload)
    val latestZipHolder by rememberUpdatedState(zipHolder)
    val latestHighlights by rememberUpdatedState(chapterHighlights)
    val latestAnchoredTerms by rememberUpdatedState(anchoredTerms)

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
                    turnControllerRef?.interrupt(EffectiveTurnReason.DISPOSED)
                    surfaceRef?.pauseRendering()
                }
                Lifecycle.Event.ON_DESTROY -> {
                    isLifecycleResumed = false
                    turnControllerRef?.recycleAndDispose()
                    turnControllerRef = null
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
            zipHolder = opened?.let { (zip, temp) -> PagedEpubZipHolder(zip, temp) }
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
    fun isRequested(wv: PagedWebView): Boolean =
        !wv.isDestroyedOrDead && wv === webViewRef && lastLoadedKey == latestContentKey
    fun isDisplayed(wv: PagedWebView): Boolean =
        isRequested(wv) && wv.chapterLoadToken != 0L && wv.presentedChapterToken == wv.chapterLoadToken


    LaunchedEffect(captureHandoffAnchor, pageLoadedKey, isLifecycleResumed) {
        if (!captureHandoffAnchor || !isLifecycleResumed) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (!isDisplayed(wv)) return@LaunchedEffect
        val token = wv.chapterLoadToken
        wv.evaluateJavascript("window.LexiPaged ? window.LexiPaged.getVisibleSentenceIndex() : -1") { result ->
            if (latestCaptureHandoffAnchor && isDisplayed(wv) && wv.chapterLoadToken == token) {
                latestOnHandoffAnchorCaptured(result?.toIntOrNull() ?: -1)
            }
        }
    }

    // Live configuration & typography updates while on the same chapter
    LaunchedEffect(onTapZone != null,pageLoadedKey,isLifecycleResumed) {
        val wv=webViewRef ?: return@LaunchedEffect
        if(isLifecycleResumed && isDisplayed(wv)) wv.evaluateJavascript("window.__lexiCustomTapZones = ${onTapZone != null};",null)
    }
    LaunchedEffect(readerSettings, hasPrevChapter, hasNextChapter, contentKey, pageLoadedKey, isLifecycleResumed) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead &&
            (wv.appliedReaderSettings != readerSettings ||
                wv.appliedChapterEdges != (hasPrevChapter to hasNextChapter))) {
            runCatching {
                val previousSettings = wv.appliedReaderSettings
                val geometryChanged = previousSettings == null || readerSettings.typographyDiffersFrom(previousSettings)
                val preserveAnchor = previousSettings != null && geometryChanged
                wv.appliedReaderSettings = readerSettings
                wv.appliedChapterEdges = hasPrevChapter to hasNextChapter
                wv.hasPrevChapter = hasPrevChapter
                wv.hasNextChapter = hasNextChapter
                // Capture before any style mutation; all updates run together before the
                // final single geometry measurement. Existing chapter boot stays untouched.
                val capture = if (preserveAnchor) "window.LexiPaged && window.LexiPaged.captureStyleAnchor();" else ""
                val isToggleAxisSwitch = previousSettings != null &&
                    previousSettings.horizontalForVerticalChapters != readerSettings.horizontalForVerticalChapters
                val captureSwitchSentence = if (isToggleAxisSwitch) {
                    """
                    var __lexiSwitchSentenceIdx = -1;
                    try {
                      var vcPre = window.LexiCompat && window.LexiCompat.vertical;
                      if (!(vcPre && vcPre.isActive && vcPre.isActive())) {
                        var nodes = document.body ? document.body.querySelectorAll('.lexi-s[data-idx]') : [];
                        var vw = window.innerWidth || document.documentElement.clientWidth || 0;
                        var vh = window.innerHeight || document.documentElement.clientHeight || 0;
                        for (var si = 0; si < nodes.length; si++) {
                          var sr = nodes[si].getClientRects();
                          var vis = false;
                          for (var sj = 0; sj < sr.length; sj++) {
                            var b = sr[sj];
                            if (b.right > 0 && b.left < vw && b.bottom > 0 && b.top < vh && b.right > b.left) { vis = true; break; }
                          }
                          if (vis) { __lexiSwitchSentenceIdx = parseInt(nodes[si].getAttribute('data-idx'), 10); break; }
                        }
                      }
                    } catch (e) {}
                    """.trimIndent()
                } else ""
                val restoreSwitchSentence = if (isToggleAxisSwitch) {
                    """
                    try {
                      var vcPost = window.LexiCompat && window.LexiCompat.vertical;
                      if (vcPost && vcPost.isActive && vcPost.isActive() && __lexiSwitchSentenceIdx >= 0) {
                        vcPost.revealSentence(__lexiSwitchSentenceIdx, 'instant');
                      }
                    } catch (e) {}
                    """.trimIndent()
                } else ""
                val fonts = buildFontFaceInjectionScript(readerSettings.customFontName, readerSettings.typography.roleFonts, readerSettings.publisherFonts)
                val theme = buildThemeInjectionScript(readerSettings, forceScrollMode = true)
                val custom = buildUserCustomCssScript(readerSettings.customCss)
                val aids = buildReadingAidsInjectionScript(readerSettings)
                // Color/paper/animation-only changes refresh paint caches without changing
                // the page geometry or quantizing the reader's saved ratio.
                val finalRefresh = if (geometryChanged) "window.LexiPaged.recalc();" else "window.LexiPaged.refreshPaint();"
                val marginPx = readerSettings.horizontalMarginDp.coerceIn(8, 48)
                val layout = readerSettings.typography.layout
                val margins = layout.margins(marginPx,true)
                val speedMs = readerSettings.pageTurnSpeedMs.coerceIn(150, 600)
                val animStyle = readerSettings.pageTurnStyle.name
                val hasPrevJs = if (hasPrevChapter) "true" else "false"
                val hasNextJs = if (hasNextChapter) "true" else "false"
                val condensePctNow = if (readerSettings.usePublisherStyling && !readerSettings.typography.effectiveOverride(com.example.data.prefs.TypographyOverrideField.CONDENSE)) {
                    100
                } else {
                    readerSettings.typography.layout.condense.coerceIn(75, 125)
                }
                wv.evaluateJavascript(
                    """
                    (function(){
                      window.__lexiFlipWrapped = true; window.__lexiPagedMode = true;
                      window.__lexiPagedCondensePct = $condensePctNow;
                      $captureSwitchSentence
                      $capture
                      $fonts
                      $theme
                      $custom
                      $aids
                      window.LexiCompat && window.LexiCompat.apply(window.__lexiCompatConfig);
                      window.LexiPaged && window.LexiPaged.reassertStyles && window.LexiPaged.reassertStyles(false);
                      window.__lexiTapZonesEnabled = false;
                      window.lexiPageAnimate = function(){};
                      window.lexiChapterIn = function(){};
                      if (window.LexiPaged) {
                        window.lexiFlipPage = function(d){ return window.LexiPaged.flip(d || 0); };
                        window.lexiGoToPage = function(p, a){ return window.LexiPaged.goToPage(p, !!a); };
                        window.lexiRecalcPagination = function(j){ return window.LexiPaged.recalc(j); };
                        window.LexiPaged.configure({
                          pageAnimation: '$animStyle',
                          speedMs: $speedMs,
                          marginPx: $marginPx,
                          marginLeftPx: ${margins.left}, marginRightPx: ${margins.right},
                          marginTopPx: ${margins.top}, marginBottomPx: ${margins.bottom},
                          wideSpread: ${layout.wideSpread},
                          condensePct: $condensePctNow
                        });
                        window.LexiPaged.setChapters({ hasPrev: $hasPrevJs, hasNext: $hasNextJs });
                        $finalRefresh
                        $restoreSwitchSentence
                      }
                    })();
                    """.trimIndent(),
                    null
                )
                wv.evaluateJavascript(buildHighlightsInjectionScript(latestHighlights), null)
                wv.evaluateJavascript("window.lexiRepaintWordHighlight && window.lexiRepaintWordHighlight();", null)
            }
        }
    }

    // Word paint goes through the same four functions as the scroll reader. The paged
    // engine rebuilds the range itself after a clone or a commit, so re-sending the same
    // frame after a page load is all that is needed here.
    LaunchedEffect(wordPaint, pageLoadedKey, isLifecycleResumed) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            runCatching { wv.evaluateJavascript(buildWordPaintScript(wordPaint), null) }
        }
    }

    // Neighbor chapter boundary peel synchronization
    LaunchedEffect(prevChapterPayload, nextChapterPayload, pageLoadedKey, isLifecycleResumed) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            val prevQuoted = prevChapterPayload?.htmlWithSentenceSpans?.let { JSONObject.quote(it) } ?: "null"
            val prevBaseQuoted = prevChapterPayload?.baseUrl?.let { JSONObject.quote(it) } ?: "null"
            val nextQuoted = nextChapterPayload?.htmlWithSentenceSpans?.let { JSONObject.quote(it) } ?: "null"
            val nextBaseQuoted = nextChapterPayload?.baseUrl?.let { JSONObject.quote(it) } ?: "null"
            runCatching {
                wv.evaluateJavascript(
                    """
                    (function(){
                      if (window.LexiPaged) {
                        window.LexiPaged.setNeighbor('prev', $prevQuoted, $prevBaseQuoted);
                        window.LexiPaged.setNeighbor('next', $nextQuoted, $nextBaseQuoted);
                      }
                    })();
                    """.trimIndent(),
                    null
                )
            }
        }
    }

    LaunchedEffect(chapterHighlights, pageLoadedKey, isLifecycleResumed) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            runCatching {
                wv.evaluateJavascript(buildHighlightsInjectionScript(chapterHighlights), null)
                wv.evaluateJavascript("window.LexiPaged && window.LexiPaged.invalidate();", null)
            }
        }
    }

    // Changing the sentence only paints it. Explicit Follow is the only
    // action that re-enables automatic navigation after a manual page turn.
    LaunchedEffect(followSpeech, pageLoadedKey, isLifecycleResumed) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            wv.evaluateJavascript("window.LexiPaged && window.LexiPaged.setSpeechFollow($followSpeech);", null)
        }
    }
    LaunchedEffect(activeSentenceIndex, followSpeech, jumpToHighlightedSentence, pageLoadedKey, isLifecycleResumed) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            val isActive = if (activeSentenceIndex >= 0) "true" else "false"
            val navigate = followSpeech || jumpToHighlightedSentence
            runCatching {
                wv.evaluateJavascript(
                    "window.__lexiTtsActive = $isActive; window.lexiHighlightSentence && window.lexiHighlightSentence($activeSentenceIndex, $navigate, $jumpToHighlightedSentence);",
                    null
                )
            }
        }
    }

    var lastHandledPageJumpTs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(targetPageTrigger, pageLoadedKey, isLifecycleResumed) {
        val trigger = targetPageTrigger ?: return@LaunchedEffect
        if (trigger.second == lastHandledPageJumpTs) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            lastHandledPageJumpTs = trigger.second
            runCatching {
                wv.evaluateJavascript("window.LexiPaged && window.LexiPaged.goToUserPage(${trigger.first});", null)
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
            val dir = if (trigger.first >= 0) TurnDirection.NEXT else TurnDirection.PREV
            val tc = turnControllerRef
            fun emitProgrammaticFailure(reason: EffectiveTurnReason) {
                val style = latestSettings.pageTurnStyle
                val backend = if (style == PageTurnStyle.NONE) TurnBackend.NATIVE_INSTANT else TurnBackend.NATIVE_BITMAP_COMPOSITOR
                val id = tc?.coordinator?.nextTurnIdentity(
                    documentToken = wv.chapterLoadToken,
                    presentedChapterToken = wv.presentedChapterToken,
                    layoutRevision = 0,
                    activeViewId = System.identityHashCode(wv)
                ) ?: TurnIdentity(wv.chapterLoadToken, wv.presentedChapterToken, 0, 0L, System.identityHashCode(wv))
                latestOnTurnTelemetry(
                    TurnTelemetryRecord(
                        selectedStyle = style,
                        effectiveStyle = null,
                        outcome = TurnOutcome.ERROR,
                        reason = reason,
                        backend = backend,
                        identity = id,
                        targetKind = TurnTargetKind.SAME_CHAPTER,
                        direction = dir,
                        fromPage = 0,
                        toPage = 0
                    )
                )
            }
            if (wv.isLogicalScrollerX) {
                if (tc != null) {
                    val id = tc.coordinator.nextTurnIdentity(wv.chapterLoadToken, wv.presentedChapterToken, 0, System.identityHashCode(wv))
                    val rec = tc.coordinator.recordUnsupported(
                        identity = id,
                        selectedStyle = latestSettings.pageTurnStyle,
                        direction = dir,
                        targetKind = TurnTargetKind.SAME_CHAPTER,
                        fromPage = 0,
                        toPage = 0,
                        reason = EffectiveTurnReason.LOGICAL_SCROLLER_VERTICAL,
                        backend = TurnBackend.LOGICAL_SCROLLER_X
                    )
                    latestOnTurnTelemetry(rec)
                }
                runCatching {
                    wv.evaluateJavascript("window.LexiPaged && window.LexiPaged.flip(${trigger.first});", null)
                }
            } else if (tc == null) {
                emitProgrammaticFailure(EffectiveTurnReason.CONTROLLER_BUSY)
            } else if (!isDisplayed(wv)) {
                emitProgrammaticFailure(EffectiveTurnReason.NOT_DISPLAYED)
            } else {
                val bgArgb = effectiveBgColor.toArgb()
                val dark = androidx.core.graphics.ColorUtils.calculateLuminance(bgArgb) < 0.45
                tc.startTurn(
                    webView = wv,
                    direction = dir,
                    interactive = false,
                    style = latestSettings.pageTurnStyle,
                    speedMs = latestSettings.pageTurnSpeedMs.coerceIn(150, 600),
                    paperColor = bgArgb,
                    isDarkPaper = dark,
                    fingerYRatio = 0.56f,
                    expectedDocumentToken = wv.chapterLoadToken,
                    presentedChapterToken = wv.presentedChapterToken,
                    isStillValid = { isDisplayed(wv) },
                    onRejected = { reason -> emitProgrammaticFailure(reason) }
                )
            }
        }
    }

    var lastHandledRatioJumpTs by remember { mutableLongStateOf(0L) }
    LaunchedEffect(ratioJumpTrigger, pageLoadedKey, isLifecycleResumed) {
        val trigger = ratioJumpTrigger ?: return@LaunchedEffect
        if (trigger.second == lastHandledRatioJumpTs) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            lastHandledRatioJumpTs = trigger.second
            val ratio = trigger.first.coerceIn(0f, 1f).toString()
            runCatching {
                wv.evaluateJavascript("window.LexiPaged && window.LexiPaged.goToRatio($ratio, false);", null)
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
                    Text("Reload Paged Chapter View")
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
                        .testTag("paged_reader"),
                    factory = { ctx ->
                        ReaderChapterSurface(ctx, createContent = {
                        PagedWebView(ctx).apply {
                            layoutParams = ViewGroup.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.MATCH_PARENT
                            )
                            setBackgroundColor(effectiveBgColor.toArgb())
                            isHorizontalScrollBarEnabled = false
                            isVerticalScrollBarEnabled = false
                            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                                setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, true)
                            }
                            settings.apply {
                                javaScriptEnabled = true
                                domStorageEnabled = false
                                cacheMode = WebSettings.LOAD_NO_CACHE
                                builtInZoomControls = false
                                displayZoomControls = false
                                useWideViewPort = false
                                loadWithOverviewMode = false
                                allowFileAccess = false
                                allowContentAccess = false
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
                                PagedJsBridge(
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
                                    onPagedPositionChangedCallback = { state, token ->
                                        post {
                                            // The old document can still post a callback while the
                                            // replacement is loading. Ignore it, including its ratio.
                                            if (isRequested(this@apply) && chapterLoadToken == token) {
                                                if (token != presentedChapterToken) {
                                                    pendingPageState = state
                                                } else {
                                                    latestOnPageStateChanged(state.page, state.total)
                                                    latestOnProgressRatioChanged(state.savedRatio)
                                                    latestOnVisibleSentenceChanged(state.visibleSentence)
                                                }
                                            }
                                        }
                                    },
                                    onUserPageNavigationCallback = {
                                        post { if (isDisplayed(this@apply)) latestOnUserPageNavigation() }
                                    },
                                    onPageBoundaryReachedCallback = { dir, sequence ->
                                        post {
                                            val accepted = if (!isDisplayed(this@apply)) false
                                            else if (dir < 0 && latestHasPrevChapter) latestOnPrevChapter()
                                            else if (dir > 0 && latestHasNextChapter) latestOnNextChapter()
                                            else {
                                                if (dir > 0) latestOnEndOfBook()
                                                false
                                            }
                                            if (sequence != null && !isDestroyedOrDead) {
                                                evaluateJavascript("window.LexiPaged && window.LexiPaged.acknowledgeBoundary($sequence,$accepted);", null)
                                            }
                                        }
                                    },
                                    onCenterTappedCallback = {
                                        post { if (isDisplayed(this@apply)) latestOnCenterTapped() }
                                    },
                                    onPagedSurfaceTappedCallback = {
                                        post {
                                            if (isDisplayed(this@apply)) {
                                                // The DOM has already ruled out links/highlights/selection.
                                                // Use actual native coordinates, never its synthetic click XY.
                                                val zone = consumeNativeTapZone()
                                                if (zone != null) latestTapZone?.invoke(zone)
                                            }
                                        }
                                    },
                                    onPageTurnCommittedCallback = {
                                        post {
                                            if (isDisplayed(this@apply)) {
                                                latestPageTurnHaptic()
                                                latestPageTurnSound()
                                            }
                                        }
                                    },
                                    onExternalLinkClickedCallback = { url ->
                                        post { if (isDisplayed(this@apply)) latestOnExternalLink(url) }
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
                                    onHighlightTappedCallback = { id ->
                                        post { if (isDisplayed(this@apply)) latestOnHighlightTapped(id) }
                                    },
                                    onActiveSentenceCenterYCallback = { frac ->
                                        post { if (isDisplayed(this@apply)) latestOnActiveSentenceCenterY(frac) }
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
                                                if (token != presentedChapterToken) {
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
                                                if (token != presentedChapterToken) {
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
                                                if (token != presentedChapterToken) {
                                                    pendingLogicalState = state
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
                            onLogicalUserScrollStarted = {
                                if (isDisplayed(this@apply)) latestOnUserPageNavigation()
                            }
                            onPullTriggered = { dir ->
                                if (isDisplayed(this@apply)) when (dir) {
                                    ChapterPullDirection.NEXT -> if (latestHasNextChapter) latestOnNextChapter() else latestOnEndOfBook()
                                    ChapterPullDirection.PREV -> if (latestHasPrevChapter) latestOnPrevChapter()
                                    ChapterPullDirection.NONE -> Unit
                                }
                            }
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    if ((view as? PagedWebView)?.isDestroyedOrDead == true) return true
                                    val url = request?.url?.toString().orEmpty()
                                    if (!url.startsWith(EpubParser.ASSET_BASE_URL) && isSafeExternalUrl(url)) {
                                        post { if (isDisplayed(this@apply)) latestOnExternalLink(url) }
                                        return true
                                    }
                                    if (url.startsWith(EpubParser.ASSET_BASE_URL) ||
                                        url.startsWith("content://") ||
                                        url.startsWith("file://") ||
                                        url.startsWith("about:blank#") ||
                                        url.startsWith("#")
                                    ) {
                                        post { if (isDisplayed(this@apply)) latestOnInternalLink(url) }
                                        return true
                                    }
                                    return true
                                }

                                override fun shouldInterceptRequest(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): WebResourceResponse? {
                                    if ((view as? PagedWebView)?.isDestroyedOrDead == true) return null
                                    val url = request?.url?.toString() ?: return null
                                    return runCatching {
                                        val corsHeaders = mapOf("Access-Control-Allow-Origin" to "*")
                                        ReaderBackgroundStore.intercept(ctx,url,latestSettings.themeDecor.customBackgroundId)?.let { return@runCatching it }
                                        if (url == "${EpubParser.ASSET_BASE_URL}__lexi_assets/paged-engine.js") {
                                            return@runCatching WebResourceResponse(
                                                "application/javascript",
                                                "UTF-8",
                                                200,
                                                "OK",
                                                corsHeaders,
                                                ctx.assets.open("paged-engine.js")
                                            )
                                        }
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
                                    val wv = view as? PagedWebView ?: return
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
                                    wv.appliedReaderSettings = settingsNow
                                    wv.appliedChapterEdges = latestHasPrevChapter to latestHasNextChapter
                                    wv.hasPrevChapter = latestHasPrevChapter
                                    wv.hasNextChapter = latestHasNextChapter
                                    val marginPx = settingsNow.horizontalMarginDp.coerceIn(8, 48)
                                    val layout = settingsNow.typography.layout
                                    val margins = layout.margins(marginPx,true)
                                    val speedMs = settingsNow.pageTurnSpeedMs.coerceIn(150, 600)
                                    val animStyle = settingsNow.pageTurnStyle.name
                                    val hasPrevJs = if (latestHasPrevChapter) "true" else "false"
                                    val hasNextJs = if (latestHasNextChapter) "true" else "false"
                                    val prevQuoted = latestPrevPayload?.htmlWithSentenceSpans?.let { JSONObject.quote(it) } ?: "null"
                                    val prevBaseQuoted = latestPrevPayload?.baseUrl?.let { JSONObject.quote(it) } ?: "null"
                                    val nextQuoted = latestNextPayload?.htmlWithSentenceSpans?.let { JSONObject.quote(it) } ?: "null"
                                    val nextBaseQuoted = latestNextPayload?.baseUrl?.let { JSONObject.quote(it) } ?: "null"
                                    val initPage = latestInitialPage
                                    val initRatio = latestInitialRatio
                                    val initAnchor = latestInitialAnchor
                                    val activeIdx = latestActiveSentence
                                    val followNow = latestFollowSpeech
                                    val jumpNow = latestJumpToHighlight
                                    val navigateHighlight = followNow || jumpNow
                                    val handoffPositionJs = buildPagedHandoffPositionScript(latestInitialHandoffSentence, latestInitialHandoffRatio, navigateHighlight)

                                    // 1. Pre-set __lexiFlipWrapped = true so buildThemeInjectionScript never wraps lexiFlipPage
                                    //    with legacy document.body.animate (which destroys translate3d(-pageIndex * pageW) and crashes WebView).
                                    view?.evaluateJavascript("window.__lexiFlipWrapped = true; window.__lexiPagedMode = true;", null)
                                    view?.evaluateJavascript(buildFontFaceInjectionScript(settingsNow.customFontName, settingsNow.typography.roleFonts, settingsNow.publisherFonts), null)
                                    view?.evaluateJavascript(publisherFontScript, null)
                                    val condensePctBoot = if (settingsNow.usePublisherStyling && !settingsNow.typography.effectiveOverride(com.example.data.prefs.TypographyOverrideField.CONDENSE)) {
                                        100
                                    } else {
                                        settingsNow.typography.layout.condense.coerceIn(75, 125)
                                    }
                                    view?.evaluateJavascript("window.__lexiPagedCondensePct = $condensePctBoot;", null)
                                    view?.evaluateJavascript(buildThemeInjectionScript(settingsNow, forceScrollMode = true), null)
                                    view?.evaluateJavascript(buildUserCustomCssScript(settingsNow.customCss), null)
                view?.evaluateJavascript("window.LexiPaged && window.LexiPaged.reassertStyles && window.LexiPaged.reassertStyles();", null)

                                    // 2. Inject and initialize the self-contained the paged reader Paged Engine (`paged-engine.js`)
                                    view?.evaluateJavascript(readingAidsScript, null)
                                    view?.evaluateJavascript(typographyAidsScript, null)
                                    view?.evaluateJavascript(compatibilityScript, null)
                                    view?.evaluateJavascript("window.LexiCompat && window.LexiCompat.apply(window.__lexiCompatConfig);", null)
                                    view?.evaluateJavascript("window.__lexiCustomTapZones = ${latestTapZone != null};",null)
                                    if (pagedEngineScriptText.isNotBlank()) {
                                        view?.evaluateJavascript(pagedEngineScriptText, null)
                                    }

                                    val ratioRestoreJs = if (initRatio != null && initRatio > 0f && initPage == 0) {
                                        val rStr = initRatio.coerceIn(0f, 1f).toString()
                                        "window.LexiPaged.goToRatio($rStr, false);"
                                    } else ""

                                    val anchorJs = if (!initAnchor.isNullOrBlank()) {
                                        "window.lexiScrollToAnchor && window.lexiScrollToAnchor(${JSONObject.quote(initAnchor)});"
                                    } else ""

                                    view?.evaluateJavascript(
                                        """
                                        (function(){
                                          window.__lexiTapZonesEnabled = false;
                                          window.lexiPageAnimate = function(){};
                                          window.lexiChapterIn = function(){};
                                          if (window.lexiApplyAnchoredTerms) {
                                            window.lexiApplyAnchoredTerms($anchoredJson);
                                          }
                                          ${buildReadingAidsInjectionScript(settingsNow)}
                                          if (window.LexiPaged) {
                                            window.lexiFlipPage = function(d){ return window.LexiPaged.flip(d || 0); };
                                            window.lexiGoToPage = function(p, a){ return window.LexiPaged.goToPage(p, !!a); };
                                            window.lexiRecalcPagination = function(j){ return window.LexiPaged.recalc(j); };
                                            window.LexiPaged.configure({
                                              pageAnimation: '$animStyle',
                                              speedMs: $speedMs,
                                              marginPx: $marginPx,
                          marginLeftPx: ${margins.left}, marginRightPx: ${margins.right},
                          marginTopPx: ${margins.top}, marginBottomPx: ${margins.bottom},
                          wideSpread: ${layout.wideSpread},
                          condensePct: $condensePctBoot
                                            });
                                            window.LexiPaged.setChapters({ hasPrev: $hasPrevJs, hasNext: $hasNextJs });
                                            window.LexiPaged.setNeighbor('prev', $prevQuoted, $prevBaseQuoted);
                                            window.LexiPaged.setNeighbor('next', $nextQuoted, $nextBaseQuoted);
                                            window.LexiPaged.setNativeCompositorEnabled && window.LexiPaged.setNativeCompositorEnabled(true);
                                            window.LexiPaged.invalidate();
                                          }
                                        })();
                                        """.trimIndent(),
                                        null
                                    )
                                    wv.evaluateJavascript(buildHighlightsInjectionScript(latestHighlights), null)
                                    val positionScript = """
                                        (function(){
                                          if (window.LexiPaged) {
                                            window.LexiPaged.recalc($initPage);
                                            $ratioRestoreJs
                                            window.LexiPaged.setSpeechFollow($followNow);
                                          }
                                          $anchorJs
                                          $handoffPositionJs
                                          ${if (activeIdx >= 0) "window.lexiHighlightSentence && window.lexiHighlightSentence($activeIdx, $navigateHighlight, $jumpNow);" else ""}
                                        })();
                                    """.trimIndent()
                                    surface.present(token, positionScript, canPresent = { isRequested(wv) && wv.chapterLoadToken == token }) {
                                        if (!isRequested(wv) || wv.chapterLoadToken != token) return@present
                                        consecutiveRendererFailures = 0
                                        wv.presentedChapterToken = token
                                        pageLoadedKey = lastLoadedKey
                                        latestOnDocumentPresented()
                                        wv.pendingAxisState?.let { axisState ->
                                            wv.isLogicalScrollerX = axisState.isLogicalScrollerX
                                            wv.logicalAxis = axisState.axis
                                            if (!axisState.isLogicalScrollerX) wv.logicalScrollState = null
                                            latestOnAxisStateChanged(axisState)
                                        }
                                        wv.pendingAxisState = null
                                        wv.pendingLogicalState?.let { state ->
                                            if (wv.isLogicalScrollerX) {
                                                wv.logicalAxis = ReaderDocumentAxis.fromJs(state.axis)
                                                wv.logicalScrollState = state
                                            }
                                        }
                                        wv.pendingLogicalState = null
                                        wv.pendingPageState?.let { state ->
                                            latestOnPageStateChanged(state.page, state.total)
                                            latestOnProgressRatioChanged(state.savedRatio)
                                            latestOnVisibleSentenceChanged(state.visibleSentence)
                                        }
                                        wv.pendingPageState = null
                                    }
                                    }
                                }

                                override fun onRenderProcessGone(
                                    view: WebView?,
                                    detail: RenderProcessGoneDetail?
                                ): Boolean {
                                    Log.w(
                                        "PagedReader",
                                        "WebView renderer terminated (didCrash=${detail?.didCrash()}); recovering cleanly."
                                    )
                                    val dead = view as? PagedWebView
                                    if (dead?.isDestroyedOrDead == true) return true
                                    val owner = dead?.parent as? ReaderChapterSurface<*>
                                    if (owner != null) owner.dispose()
                                    else if (dead != null) destroyPagedWebViewSafely(dead)
                                    if (owner !== surfaceRef) return true
                                    turnControllerRef?.recycleAndDispose()
                                    turnControllerRef = null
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
                        }, destroyContent = ::destroyPagedWebViewSafely).also { surface ->
                            surfaceRef = surface
                            val tc = NativePageTurnController(
                                compositorView = surface.compositorView,
                                onTurnTelemetry = { rec -> latestOnTurnTelemetry(rec) },
                                onBoundaryRequested = { dir ->
                                    when (dir) {
                                        TurnDirection.PREV -> if (latestHasPrevChapter) latestOnPrevChapter() else false
                                        TurnDirection.NEXT -> if (latestHasNextChapter) latestOnNextChapter() else {
                                            latestOnEndOfBook()
                                            false
                                        }
                                    }
                                },
                                onEndOfBookReached = { latestOnEndOfBook() },
                                onCapturePhaseChanged = { active -> latestOnTurnCapturePhaseChanged(active) }
                            )
                            turnControllerRef = tc
                            surface.onChapterPresented = { incoming, token ->
                                incoming.nativeTurnController = tc
                                tc.onChapterSurfacePresented(incoming, token)
                            }
                            surface.onChapterLoadFailed = { failedToken, reason ->
                                tc.onChapterSurfaceFailed(reason, failedToken)
                            }
                            surface.onSurfaceEvent = { ev ->
                                latestOnChapterSurfaceEvent?.invoke(ev)
                            }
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
                            turnControllerRef?.onBoundaryLoadStarted(token)
                            webViewRef = wv
                            wv.setBackgroundColor(effectiveBgColor.toArgb())
                            wv.chapterLoadToken = token
                            wv.pendingPageState = null
                            Log.d("LexiReaderRender", "paged load chapter=${chapterPayload.chapterIndex} token=$token")
                            wv.loadDataWithBaseURL(
                                chapterPayload.baseUrl,
                                stampReaderChapterDocument(chapterPayload.htmlWithSentenceSpans, token),
                                "text/html",
                                "UTF-8",
                                null
                            )
                        }
                        webViewRef?.takeIf { !it.isDestroyedOrDead }?.let { wv ->
                            wv.nativeTurnController = turnControllerRef
                            wv.onNativeHorizontalDragTurn = { dir, fingerY ->
                                val tc = turnControllerRef
                                if (tc != null && !wv.isLogicalScrollerX && isDisplayed(wv)) {
                                    val bgArgb = effectiveBgColor.toArgb()
                                    val dark = androidx.core.graphics.ColorUtils.calculateLuminance(bgArgb) < 0.45
                                    tc.startTurn(
                                        webView = wv,
                                        direction = dir,
                                        interactive = true,
                                        style = latestSettings.pageTurnStyle,
                                        speedMs = latestSettings.pageTurnSpeedMs.coerceIn(150, 600),
                                        paperColor = bgArgb,
                                        isDarkPaper = dark,
                                        fingerYRatio = fingerY,
                                        expectedDocumentToken = wv.chapterLoadToken,
                                        presentedChapterToken = wv.presentedChapterToken,
                                        isStillValid = { isDisplayed(wv) }
                                    )
                                } else false
                            }
                            wv.gestureControls = gestureControls?.let { controls ->
                                controls.copy(onPreview={value->if(isDisplayed(wv))controls.onPreview(value)},
                                    onFinished={value->if(isDisplayed(wv))controls.onFinished(value)})
                            }
                            wv.setBackgroundColor(effectiveBgColor.toArgb())
                        }
                    },
                    onRelease = { surface ->
                        turnControllerRef?.recycleAndDispose()
                        turnControllerRef = null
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

/** Keep the ratio page if the captured sentence is already visible; otherwise jump before paint. */
internal fun buildPagedHandoffPositionScript(sentence: Int?, ratio: Float?, followingSpeech: Boolean): String {
    if (sentence == null || followingSpeech) return ""
    val fallback = ratio?.coerceIn(0f,1f) ?: 0f
    return """
        (function(){
          if (!window.LexiPaged) return;
          var vc = window.LexiCompat && window.LexiCompat.vertical;
          if (vc && vc.isActive()) {
            var vEl = $sentence >= 0 && document.querySelector('.lexi-s[data-idx="' + $sentence + '"]');
            if (vEl && vc.revealSentence($sentence, 'instant')) return;
            window.LexiPaged.goToRatio($fallback, false);
            return;
          }
          window.LexiPaged.goToRatio($fallback, false);
          var el = $sentence >= 0 && document.querySelector('.lexi-s[data-idx="' + $sentence + '"]');
          if (!el) return;
          var visible = Array.prototype.some.call(el.getClientRects(),function(r){return r.right>0&&r.left<window.innerWidth&&r.bottom>0&&r.top<window.innerHeight;});
          if (!visible) window.LexiPaged.goToPage(window.LexiPaged.pageForElement(el),false);
        })();
    """.trimIndent()
}
