package com.example.ui.components

import android.content.Context
import android.graphics.Color
import android.util.Log
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils

/**
 * Double-buffered chapter handoff. The outgoing WebView stays attached and
 * visible while another, equally sized WebView prepares the requested document
 * behind it. No software bitmap or timed reveal of an unpainted document.
 *
 * Only the ready view receives reader gestures. At most two WebViews exist:
 * a presented chapter and a candidate. Rapid requests replace the candidate,
 * not the visible page. A failed candidate leaves the presented page intact.
 */
internal class ReaderChapterSurface<T : WebView>(
    context: Context,
    private val createContent: () -> T,
    private val destroyContent: (T) -> Unit
) : FrameLayout(context) {
    private val epoch = ReaderHandoffEpoch()
    private val buffers = ReaderChapterBuffers<T>()
    private val active: T? get() = buffers.active
    private val pending: T? get() = buffers.pending
    private var disposed = false
    private var paused = false
    private var watchdog: Runnable? = null
    val isDisposed: Boolean get() = disposed
    private var retry: (() -> Unit)? = null
    private val blocker = FrameLayout(context).apply {
        isClickable = true
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }
    private val status = TextView(context).apply {
        gravity = Gravity.CENTER
        textSize = 16f
        val pad = (16 * resources.displayMetrics.density).toInt()
        setPadding(pad, pad, pad, pad)
    }
    val compositorView = PageTurnCompositorView(context)
    var onChapterPresented: ((T, Long) -> Unit)? = null
    var onChapterLoadFailed: ((Long, EffectiveTurnReason) -> Unit)? = null
    var onSurfaceEvent: ((ChapterSurfaceEvent) -> Unit)? = null
    private val fullSize: LayoutParams
        get() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    init {
        clipChildren = true
        addView(compositorView, fullSize)
        blocker.addView(status, LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.CENTER))
        addView(blocker, fullSize)
    }

    fun beginLoad(paperColor: Int, onRetry: () -> Unit): Pair<T, Long>? {
        check(!disposed)
        val request = epoch.begin()
        // Retire a superseded candidate before allocating the next one.
        releasePending()
        retry = onRetry
        setBackgroundColor(paperColor)
        blocker.setBackgroundColor(if (active == null) paperColor else Color.TRANSPARENT)
        blocker.setOnClickListener(null)
        blocker.isClickable = true
        blocker.visibility = View.VISIBLE
        status.text = "Loading chapter…"
        status.setTextColor(if (ColorUtils.calculateLuminance(paperColor) > 0.5) Color.BLACK else Color.WHITE)
        status.setBackgroundColor(paperColor)
        status.visibility = if (active == null) View.VISIBLE else View.GONE
        active?.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        val incoming = try {
            createContent()
        } catch (e: RuntimeException) {
            Log.w("LexiReaderRender", "could not allocate incoming WebView token=$request", e)
            showRetry()
            return null
        }
        buffers.stage(incoming)
        // A real native candidate now owns the accepted JS chapter hold.
        // The old renderer is display-only until visual readiness or failure.
        active?.let { outgoing ->
            runCatching {
                outgoing.evaluateJavascript("window.LexiPaged && window.LexiPaged.confirmBoundarySurface();", null)
            }
        }
        incoming.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
        incoming.settings.offscreenPreRaster = true
        // Attached and VISIBLE (not alpha zero/GONE) so the compositor can
        // prepare the frame. The outgoing chapter remains above it.
        addView(incoming, 0, fullSize)
        if (paused) incoming.onPause()
        else {
            incoming.onResume()
            incoming.resumeTimers()
        }
        blocker.bringToFront()
        if (compositorView.visibility == View.VISIBLE) {
            compositorView.bringToFront()
        }
        Log.d("LexiReaderRender", "preparing incoming chapter token=$request retainingPrevious=${active != null}")
        onSurfaceEvent?.invoke(
            ChapterSurfaceEvent.BeginLoad(
                token = request,
                uptimeMs = android.os.SystemClock.uptimeMillis(),
                retainedPreviousView = active != null,
                compositorHeldVisible = compositorView.visibility == View.VISIBLE,
                blockerMessageVisible = status.visibility == View.VISIBLE
            )
        )
        armWatchdog(request)
        // An existing page is the loading surface. Do not paint a transient
        // message over it. The watchdog still shows an actionable retry if
        // the candidate genuinely cannot become ready.
        return incoming to request
    }

    fun isCurrent(request: Long): Boolean =
        !disposed && pending != null && epoch.isCurrent(request)

    private fun armWatchdog(request: Long) {
        watchdog?.let { removeCallbacks(it) }
        watchdog = null
        if (paused || !isCurrent(request)) return
        watchdog = Runnable {
            if (isCurrent(request) && !paused) {
                Log.w("LexiReaderRender", "chapter handoff timed out; keeping previous page token=$request")
                releasePending()
                onSurfaceEvent?.invoke(
                    ChapterSurfaceEvent.LoadFailed(
                        token = request,
                        uptimeMs = android.os.SystemClock.uptimeMillis(),
                        reason = EffectiveTurnReason.SURFACE_TIMEOUT
                    )
                )
                onChapterLoadFailed?.invoke(request, EffectiveTurnReason.SURFACE_TIMEOUT)
                showRetry()
            }
        }.also { postDelayed(it, 8_000L) }
    }

    private fun showRetry() {
        // Roll back any provisional boundary preview on terminal failure.
        active?.let { outgoing ->
            runCatching {
                outgoing.evaluateJavascript("window.LexiPaged && window.LexiPaged.cancelBoundarySurface();", null)
            }
        }
        compositorView.clearAndHide()
        blocker.bringToFront()
        status.text = "Chapter couldn't load. Tap to retry."
        status.visibility = View.VISIBLE
        blocker.setOnClickListener {
            val retryAction = retry
            retry = null
            blocker.setOnClickListener(null)
            retryAction?.invoke()
        }
    }

    /** Load callbacks may arrive for an old document at the same EPUB base URL. */
    fun acceptDocument(onReady: (Long) -> Unit) {
        val request = epoch.current
        val incoming = pending ?: return
        fun probe() {
            if (!isCurrent(request) || epoch.isAccepted(request)) return
            if (paused) {
                postDelayed({ probe() }, 250L)
                return
            }
            incoming.evaluateJavascript(buildChapterReadyProbe()) { result ->
                if (!isCurrent(request) || epoch.isAccepted(request)) return@evaluateJavascript
                if (epoch.accept(request, result)) {
                    onSurfaceEvent?.invoke(
                        ChapterSurfaceEvent.DocumentAccepted(
                            token = request,
                            uptimeMs = android.os.SystemClock.uptimeMillis()
                        )
                    )
                    onReady(request)
                } else postDelayed({ probe() }, 40L)
            }
        }
        probe()
    }

    /** Position the incoming document before the compositor is asked to draw it. */
    fun present(request: Long, positionScript: String, canPresent: () -> Boolean, onPresented: () -> Unit) {
        if (!isCurrent(request) || !epoch.isAccepted(request)) return
        val incoming = pending ?: return
        var finished = false
        val beforePositionProbe = buildReaderPresentationProbe(includeVisibleImages = false)
        val probeScript = buildReaderPresentationProbe(includeVisibleImages = true)
        fun available(): Boolean = !finished && isCurrent(request) && canPresent()
        fun finish() {
            if (finished || !isCurrent(request) || !canPresent()) return
            if (paused) {
                postDelayed({ finish() }, 250L)
                return
            }
            finished = true
            watchdog?.let { removeCallbacks(it) }
            watchdog = null
            val outgoing = buffers.commit()
            incoming.importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_AUTO
            // The next draw is guaranteed to include the requested DOM state.
            // Swap in the same frame, then release the old renderer.
            incoming.bringToFront()
            if (compositorView.visibility == View.VISIBLE) {
                compositorView.bringToFront()
            }
            blocker.visibility = View.GONE
            retry = null
            if (outgoing != null) destroyContent(outgoing)
            // Keep pre-raster enabled until the incoming surface has had a
            // visible paint opportunity, then release that extra allowance.
            incoming.postOnAnimation {
                if (!disposed && active === incoming) incoming.settings.offscreenPreRaster = false
            }
            Log.d("LexiReaderRender", "chapter visually presented token=$request")
            onSurfaceEvent?.invoke(
                ChapterSurfaceEvent.Presented(
                    token = request,
                    uptimeMs = android.os.SystemClock.uptimeMillis(),
                    compositorHeldVisible = compositorView.visibility == View.VISIBLE
                )
            )
            onPresented()
            onChapterPresented?.invoke(incoming, request)
        }
        // Readiness is not a timer. A late font or image can change the
        // last-page geometry after a position command and before a compositor
        // callback. Re-apply the same destination until the actual painted
        // layout signature matches. The existing bounded watchdog handles
        // terminal failures rather than exposing a provisional page.
        fun position() {
            if (!available()) return
            if (paused) {
                postDelayed({ position() }, 250L)
                return
            }
            fun retryWhenReady() {
                if (available()) postDelayed({ position() }, 32L)
            }
            incoming.evaluateJavascript(beforePositionProbe) before@{ before ->
                if (!available()) return@before
                if (!isReaderPresentationReady(before) || paused) {
                    retryWhenReady()
                    return@before
                }
                incoming.evaluateJavascript(positionScript) positioned@{
                    if (!available()) return@positioned
                    incoming.evaluateJavascript(probeScript) snapshot@{ positioned ->
                        if (!available()) return@snapshot
                        if (!isReaderPresentationReady(positioned) || paused) {
                            retryWhenReady()
                            return@snapshot
                        }
                        incoming.postVisualStateCallback(request, object : WebView.VisualStateCallback() {
                            override fun onComplete(requestId: Long) {
                                if (requestId != request || !available()) return
                                incoming.postOnAnimation {
                                    incoming.postOnAnimation frame@{
                                        if (!available()) return@frame
                                        if (paused) {
                                            retryWhenReady()
                                            return@frame
                                        }
                                        incoming.evaluateJavascript(probeScript) verified@{ painted ->
                                            if (!available()) return@verified
                                            if (!paused && painted == positioned && isReaderPresentationReady(painted)) {
                                                finish()
                                            } else retryWhenReady()
                                        }
                                    }
                                }
                            }
                        })
                    }
                }
            }
        }
        incoming.postOnAnimation { position() }

    }

    fun resumeRendering() {
        if (disposed) return
        paused = false
        listOfNotNull(active, pending).forEach { runCatching { it.onResume() } }
        (pending ?: active)?.let { runCatching { it.resumeTimers() } }
        armWatchdog(epoch.current)
    }

    fun pauseRendering() {
        if (disposed) return
        paused = true
        watchdog?.let { removeCallbacks(it) }
        watchdog = null
        listOfNotNull(active, pending).forEach { runCatching { it.onPause() } }
        (pending ?: active)?.let { runCatching { it.pauseTimers() } }
    }

    private fun releasePending() {
        buffers.discardPending()?.let(destroyContent)
    }

    fun dispose() {
        if (disposed) return
        disposed = true
        epoch.dispose()
        watchdog?.let { removeCallbacks(it) }
        watchdog = null
        retry = null
        blocker.setOnClickListener(null)
        onChapterPresented = null
        onChapterLoadFailed = null
        onSurfaceEvent = null
        compositorView.clearAndHide()
        releasePending()
        buffers.releaseActive()?.let(destroyContent)
    }
}


// Android evaluateJavascript returns a JSON-encoded string. Never accept a
// null/error, partially loaded image, or stale geometry as a ready frame.
internal fun isReaderPresentationReady(value: String?): Boolean =
    value?.startsWith("\"ready:") == true

internal fun buildReaderPresentationProbe(includeVisibleImages: Boolean): String =
    """
        (function(){
          var root = document.documentElement, body = document.body;
          if (!root || !body || document.readyState !== 'complete' ||
              root.clientWidth <= 0 || root.clientHeight <= 0) return 'waiting';
          // Flush style/layout before checking fonts requested by the current
          // theme, publisher typography or custom font injection.
          root.getBoundingClientRect();
          if (document.fonts && document.fonts.status === 'loading') return 'waiting';
          var images = document.images || [];
          for (var i=0; i<images.length; i++) {
            var image = images[i];
            if (image.complete) continue;
            // Offscreen images with a known intrinsic ratio/dimension do not
            // block navigation merely because their final pixels are decoding.
            // Unknown eager dimensions can still change the requested last
            // page. Lazy images outside the target viewport must not deadlock.
            var known = (image.naturalWidth > 0 && image.naturalHeight > 0) ||
                (image.getAttribute && /^[0-9]+$/.test(image.getAttribute('width') || '') &&
                 /^[0-9]+$/.test(image.getAttribute('height') || '') &&
                 +image.getAttribute('width') > 0 && +image.getAttribute('height') > 0);
            var lazy = image.loading === 'lazy';
            if (!lazy && !known) return 'waiting';
            if (!$includeVisibleImages) continue;
            var r = image.getBoundingClientRect();
            if (r.right <= 0 || r.left >= root.clientWidth || r.bottom <= 0 ||
                r.top >= root.clientHeight) continue;
            // Only now is the intended viewport positioned; request a visible
            // lazy asset eagerly so the covered incoming WebView can finish.
            if (lazy) image.loading = 'eager';
            return 'waiting';
          }
          var p = window.LexiPaged && window.LexiPaged.getState ? window.LexiPaged.getState() : null;
          return 'ready:' + [
            root.clientWidth, root.clientHeight,
            p ? p.layoutRevision : root.scrollHeight, p ? p.page : body.scrollHeight,
            p ? p.total : root.scrollWidth, p ? p.pageW : body.scrollWidth,
            window.scrollX || 0, window.scrollY || 0
          ].join(':');
        })();
    """.trimIndent()
