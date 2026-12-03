package com.example.ui.components

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.util.Log
import android.view.ActionMode
import android.view.ViewGroup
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
import com.example.data.prefs.ReaderSettings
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
private class PagedWebView(context: Context) : WebView(context) {
    var isDestroyedOrDead: Boolean = false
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
            post {
                if (!isDestroyedOrDead && isAttachedToWindow) {
                    evaluateJavascript("window.LexiPaged && window.LexiPaged.recalc();", null)
                }
            }
        }
    }

    override fun onDetachedFromWindow() {
        handler?.removeCallbacksAndMessages(null)
        activeActionMode = null
        super.onDetachedFromWindow()
    }
}

private fun destroyPagedWebViewSafely(wv: PagedWebView) {
    if (wv.isDestroyedOrDead) {
        runCatching { (wv.parent as? ViewGroup)?.removeView(wv) }
        return
    }
    wv.isDestroyedOrDead = true
    runCatching {
        wv.handler?.removeCallbacksAndMessages(null)
        wv.stopLoading()
        wv.onPause()
        wv.removeJavascriptInterface("LexiBridge")
        wv.webViewClient = WebViewClient()
        wv.webChromeClient = null
        wv.clearHistory()
        wv.removeAllViews()
        (wv.parent as? ViewGroup)?.removeView(wv)
        wv.destroy()
    }
}

private class PagedJsBridge(
    private val isAliveProvider: () -> Boolean,
    private val enableSentenceTapProvider: () -> Boolean,
    private val onSentenceTappedCallback: (Int) -> Unit,
    private val onTextSelectedCallback: (TextSelectionRectInfo) -> Unit,
    private val onPageStateChangedCallback: (Int, Int) -> Unit,
    private val onPageBoundaryReachedCallback: (Int) -> Unit,
    private val onCenterTappedCallback: () -> Unit,
    private val onExternalLinkClickedCallback: (String) -> Unit,
    private val onInternalLinkClickedCallback: (String) -> Unit,
    private val onHighlightTappedCallback: (Long) -> Unit,
    private val onActiveSentenceCenterYCallback: (Float) -> Unit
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
    fun onActiveSentenceCenterY(fraction: Float) {
        if (!isAliveProvider()) return
        if (fraction.isFinite()) {
            onActiveSentenceCenterYCallback(fraction.coerceIn(0.08f, 0.92f))
        }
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
    onPrevChapterRequested: () -> Unit,
    onNextChapterRequested: () -> Unit,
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
    onActiveSentenceCenterY: (Float) -> Unit = {},
    onCenterTapped: () -> Unit = {},
    onExternalLinkClicked: (String) -> Unit = {},
    onInternalLinkClicked: (String) -> Unit = {},
    onHighlightTapped: (Long) -> Unit = {},
    /** The word being spoken, painted over the sentence highlight. See EpubWebView. */
    wordPaint: com.example.tts.WordPaintFrame? = null,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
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
    val latestOnActiveSentenceCenterY by rememberUpdatedState(onActiveSentenceCenterY)
    val latestOnCenterTapped by rememberUpdatedState(onCenterTapped)
    val latestOnExternalLink by rememberUpdatedState(onExternalLinkClicked)
    val latestOnInternalLink by rememberUpdatedState(onInternalLinkClicked)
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
                    webViewRef?.let { wv ->
                        if (!wv.isDestroyedOrDead) {
                            runCatching {
                                wv.onResume()
                                wv.resumeTimers()
                            }
                        }
                    }
                }
                Lifecycle.Event.ON_PAUSE -> {
                    isLifecycleResumed = false
                    webViewRef?.let { wv ->
                        if (!wv.isDestroyedOrDead) {
                            runCatching {
                                wv.onPause()
                                wv.pauseTimers()
                            }
                        }
                    }
                }
                Lifecycle.Event.ON_DESTROY -> {
                    isLifecycleResumed = false
                    webViewRef?.let { wv ->
                        destroyPagedWebViewSafely(wv)
                        webViewRef = null
                    }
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

    val contentKey = remember(fileKey, chapterPayload.chapterIndex, chapterPayload.htmlWithSentenceSpans, renderGeneration) {
        "$fileKey#${chapterPayload.chapterIndex}#${chapterPayload.htmlWithSentenceSpans.length}#${chapterPayload.htmlWithSentenceSpans.hashCode()}#$renderGeneration"
    }

    // Live configuration & typography updates while on the same chapter
    LaunchedEffect(readerSettings, hasPrevChapter, hasNextChapter, pageLoadedKey, isLifecycleResumed) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey.isNotBlank() && !wv.isDestroyedOrDead) {
            runCatching {
                wv.evaluateJavascript("window.__lexiFlipWrapped = true; window.__lexiPagedMode = true;", null)
                wv.evaluateJavascript(buildFontFaceInjectionScript(readerSettings.customFontName), null)
                // Pass forceScrollMode = true so buildThemeInjectionScript only injects base colors & typography,
                // while paged-engine.js owns 100% of pagination CSS & DOM stage rules!
                wv.evaluateJavascript(buildThemeInjectionScript(readerSettings, forceScrollMode = true), null)
                wv.evaluateJavascript(buildUserCustomCssScript(readerSettings.customCss), null)
                // The theme and the custom CSS were appended after the engine's sheet, and
                // they carry !important rules too. Hand the last word back to the engine and
                // re-measure, or the column strip becomes a scroller and pages drift.
                wv.evaluateJavascript("window.LexiPaged && window.LexiPaged.reassertStyles && window.LexiPaged.reassertStyles();", null)
                val marginPx = readerSettings.horizontalMarginDp.coerceIn(8, 48)
                val speedMs = readerSettings.pageTurnSpeedMs.coerceIn(150, 600)
                val animStyle = readerSettings.pageTurnStyle.name
                val hasPrevJs = if (hasPrevChapter) "true" else "false"
                val hasNextJs = if (hasNextChapter) "true" else "false"
                wv.evaluateJavascript(
                    """
                    (function(){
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
                          marginPx: $marginPx
                        });
                        window.LexiPaged.setChapters({ hasPrev: $hasPrevJs, hasNext: $hasNextJs });
                        window.LexiPaged.invalidate();
                        window.LexiPaged.recalc();
                      }
                    })();
                    """.trimIndent(),
                    null
                )
                wv.evaluateJavascript(buildHighlightsInjectionScript(latestHighlights), null)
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

    LaunchedEffect(activeSentenceIndex, pageLoadedKey, isLifecycleResumed) {
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            val isActive = if (activeSentenceIndex >= 0) "true" else "false"
            runCatching {
                wv.evaluateJavascript(
                    "window.__lexiTtsActive = $isActive; window.lexiHighlightSentence && window.lexiHighlightSentence($activeSentenceIndex, true);",
                    null
                )
            }
        }
    }

    LaunchedEffect(targetPageTrigger, pageLoadedKey, isLifecycleResumed) {
        val trigger = targetPageTrigger ?: return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            runCatching {
                wv.evaluateJavascript("window.LexiPaged && window.LexiPaged.goToPage(${trigger.first}, false);", null)
            }
        }
    }

    LaunchedEffect(pageFlipTrigger, pageLoadedKey, isLifecycleResumed) {
        val trigger = pageFlipTrigger ?: return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            runCatching {
                wv.evaluateJavascript("window.LexiPaged && window.LexiPaged.flip(${trigger.first});", null)
            }
        }
    }

    LaunchedEffect(ratioJumpTrigger, pageLoadedKey, isLifecycleResumed) {
        val trigger = ratioJumpTrigger ?: return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        if (isLifecycleResumed && pageLoadedKey == contentKey && !wv.isDestroyedOrDead) {
            val ratio = String.format(Locale.US, "%.4f", trigger.first.coerceIn(0f, 1f))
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
                            onResume()
                            resumeTimers()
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
                                        post { if (!this@apply.isDestroyedOrDead) latestOnSentenceTapped(idx) }
                                    },
                                    onTextSelectedCallback = { rectInfo ->
                                        post {
                                            if (!this@apply.isDestroyedOrDead) {
                                                this@apply.hasActiveJsSelection = rectInfo.text.isNotBlank()
                                                latestOnTextSelected(rectInfo.text, rectInfo.sentenceIndex)
                                                latestOnTextSelectedRect(rectInfo)
                                            }
                                        }
                                    },
                                    onPageStateChangedCallback = { curPage, totalPages ->
                                        post {
                                            if (!this@apply.isDestroyedOrDead) {
                                                latestOnPageStateChanged(curPage, totalPages)
                                                val ratio = if (totalPages <= 1) 0f else {
                                                    (curPage.toFloat() / (totalPages - 1).toFloat()).coerceIn(0f, 1f)
                                                }
                                                latestOnProgressRatioChanged(ratio)
                                            }
                                        }
                                    },
                                    onPageBoundaryReachedCallback = { dir ->
                                        post {
                                            if (this@apply.isDestroyedOrDead) return@post
                                            if (dir < 0 && latestHasPrevChapter) {
                                                latestOnPrevChapter()
                                            } else if (dir > 0) {
                                                if (latestHasNextChapter) {
                                                    latestOnNextChapter()
                                                } else {
                                                    latestOnEndOfBook()
                                                }
                                            }
                                        }
                                    },
                                    onCenterTappedCallback = {
                                        post { if (!this@apply.isDestroyedOrDead) latestOnCenterTapped() }
                                    },
                                    onExternalLinkClickedCallback = { url ->
                                        post { if (!this@apply.isDestroyedOrDead) latestOnExternalLink(url) }
                                    },
                                    onInternalLinkClickedCallback = { url ->
                                        post { if (!this@apply.isDestroyedOrDead) latestOnInternalLink(url) }
                                    },
                                    onHighlightTappedCallback = { id ->
                                        post { if (!this@apply.isDestroyedOrDead) latestOnHighlightTapped(id) }
                                    },
                                    onActiveSentenceCenterYCallback = { frac ->
                                        post { if (!this@apply.isDestroyedOrDead) latestOnActiveSentenceCenterY(frac) }
                                    }
                                ),
                                "LexiBridge"
                            )
                            webViewClient = object : WebViewClient() {
                                override fun shouldOverrideUrlLoading(
                                    view: WebView?,
                                    request: WebResourceRequest?
                                ): Boolean {
                                    if ((view as? PagedWebView)?.isDestroyedOrDead == true) return true
                                    val url = request?.url?.toString().orEmpty()
                                    if (!url.startsWith(EpubParser.ASSET_BASE_URL) && isSafeExternalUrl(url)) {
                                        post { if (!this@apply.isDestroyedOrDead) latestOnExternalLink(url) }
                                        return true
                                    }
                                    if (url.startsWith(EpubParser.ASSET_BASE_URL) ||
                                        url.startsWith("content://") ||
                                        url.startsWith("file://") ||
                                        url.startsWith("about:blank#") ||
                                        url.startsWith("#")
                                    ) {
                                        post { if (!this@apply.isDestroyedOrDead) latestOnInternalLink(url) }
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
                                                val target = fontDir.listFiles()?.firstOrNull {
                                                    it.name == decoded || it.nameWithoutExtension == decoded
                                                }
                                                if (target != null && target.exists()) {
                                                    val mime = if (target.extension.equals("otf", true)) "font/otf" else "font/ttf"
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
                                    if ((view as? PagedWebView)?.isDestroyedOrDead == true) return
                                    consecutiveRendererFailures = 0
                                    pageLoadedKey = lastLoadedKey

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
                                    val marginPx = settingsNow.horizontalMarginDp.coerceIn(8, 48)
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

                                    // 1. Pre-set __lexiFlipWrapped = true so buildThemeInjectionScript never wraps lexiFlipPage
                                    //    with legacy document.body.animate (which destroys translate3d(-pageIndex * pageW) and crashes WebView).
                                    view?.evaluateJavascript("window.__lexiFlipWrapped = true; window.__lexiPagedMode = true;", null)
                                    view?.evaluateJavascript(buildFontFaceInjectionScript(settingsNow.customFontName), null)
                                    view?.evaluateJavascript(buildThemeInjectionScript(settingsNow, forceScrollMode = true), null)
                                    view?.evaluateJavascript(buildUserCustomCssScript(settingsNow.customCss), null)
                view?.evaluateJavascript("window.LexiPaged && window.LexiPaged.reassertStyles && window.LexiPaged.reassertStyles();", null)

                                    // 2. Inject and initialize the self-contained the paged reader Paged Engine (`paged-engine.js`)
                                    if (pagedEngineScriptText.isNotBlank()) {
                                        view?.evaluateJavascript(pagedEngineScriptText, null)
                                    }

                                    val ratioRestoreJs = if (initRatio != null && initRatio > 0f && initPage == 0) {
                                        val rStr = String.format(Locale.US, "%.4f", initRatio.coerceIn(0f, 1f))
                                        "window.LexiPaged.goToRatio($rStr, false);"
                                    } else ""

                                    val anchorJs = if (!initAnchor.isNullOrBlank()) {
                                        "setTimeout(function(){ window.lexiScrollToAnchor && window.lexiScrollToAnchor(${JSONObject.quote(initAnchor)}); }, 60);"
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
                                          if (window.LexiPaged) {
                                            window.lexiFlipPage = function(d){ return window.LexiPaged.flip(d || 0); };
                                            window.lexiGoToPage = function(p, a){ return window.LexiPaged.goToPage(p, !!a); };
                                            window.lexiRecalcPagination = function(j){ return window.LexiPaged.recalc(j); };
                                            window.LexiPaged.configure({
                                              pageAnimation: '$animStyle',
                                              speedMs: $speedMs,
                                              marginPx: $marginPx
                                            });
                                            window.LexiPaged.setChapters({ hasPrev: $hasPrevJs, hasNext: $hasNextJs });
                                            window.LexiPaged.setNeighbor('prev', $prevQuoted, $prevBaseQuoted);
                                            window.LexiPaged.setNeighbor('next', $nextQuoted, $nextBaseQuoted);
                                            window.LexiPaged.invalidate();
                                            window.LexiPaged.recalc($initPage);
                                            $ratioRestoreJs
                                          }
                                          $anchorJs
                                          ${if (activeIdx >= 0) "setTimeout(function(){ window.lexiHighlightSentence && window.lexiHighlightSentence($activeIdx, true); }, 80);" else ""}
                                        })();
                                        """.trimIndent(),
                                        null
                                    )
                                    view?.evaluateJavascript(buildHighlightsInjectionScript(latestHighlights), null)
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
                                    if (dead != null) {
                                        destroyPagedWebViewSafely(dead)
                                        if (webViewRef === dead) {
                                            webViewRef = null
                                        }
                                    } else {
                                        view?.let { v ->
                                            runCatching {
                                                v.stopLoading()
                                                (v.parent as? ViewGroup)?.removeView(v)
                                                v.destroy()
                                            }
                                        }
                                    }
                                    lastLoadedKey = ""
                                    pageLoadedKey = ""
                                    consecutiveRendererFailures++
                                    if (consecutiveRendererFailures <= 3) {
                                        renderGeneration++
                                    }
                                    return true
                                }
                            }
                            webViewRef = this
                        }
                    },
                    update = { wv ->
                        wv.setBackgroundColor(effectiveBgColor.toArgb())
                        if (zipOpenCompleted && lastLoadedKey != contentKey && !wv.isDestroyedOrDead) {
                            lastLoadedKey = contentKey
                            pageLoadedKey = ""
                            wv.scrollTo(0, 0)
                            wv.loadDataWithBaseURL(
                                chapterPayload.baseUrl,
                                chapterPayload.htmlWithSentenceSpans,
                                "text/html",
                                "UTF-8",
                                null
                            )
                        }
                    },
                    onRelease = { wv ->
                        destroyPagedWebViewSafely(wv)
                        if (webViewRef === wv) {
                            webViewRef = null
                        }
                    }
                )
            }
        }
    }
}
