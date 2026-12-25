package com.example.ui.components

import android.content.Context
import android.graphics.Color
import android.os.SystemClock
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
    private val fullSize: LayoutParams
        get() = LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)

    init {
        clipChildren = true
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
        Log.d("LexiReaderRender", "preparing incoming chapter token=$request retainingPrevious=${active != null}")
        armWatchdog(request)
        // Most chapter handoffs need no indicator; only signal a slow render.
        postDelayed({
            if (isCurrent(request) && active != null) status.visibility = View.VISIBLE
        }, 650L)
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
                showRetry()
            }
        }.also { postDelayed(it, 8_000L) }
    }

    private fun showRetry() {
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
                if (epoch.accept(request, result)) onReady(request)
                else postDelayed({ probe() }, 40L)
            }
        }
        probe()
    }

    /** Position the incoming document before the compositor is asked to draw it. */
    fun present(request: Long, positionScript: String, canPresent: () -> Boolean, onPresented: () -> Unit) {
        if (!isCurrent(request) || !epoch.isAccepted(request)) return
        val incoming = pending ?: return
        val deadline = SystemClock.uptimeMillis() + 1_000L
        var finished = false
        var positioned = false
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
            blocker.visibility = View.GONE
            retry = null
            if (outgoing != null) destroyContent(outgoing)
            // Keep pre-raster enabled until the incoming surface has had a
            // visible paint opportunity, then release that extra allowance.
            incoming.postOnAnimation {
                if (!disposed && active === incoming) incoming.settings.offscreenPreRaster = false
            }
            Log.d("LexiReaderRender", "chapter visually presented token=$request")
            onPresented()
        }
        fun position() {
            if (!isCurrent(request) || positioned) return
            if (paused) {
                postDelayed({ position() }, 250L)
                return
            }
            positioned = true
            incoming.evaluateJavascript(positionScript) {
                if (!isCurrent(request) || finished) return@evaluateJavascript
                incoming.postVisualStateCallback(request, object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (requestId != request || !isCurrent(requestId) || finished) return
                        incoming.postOnAnimation { incoming.postOnAnimation { finish() } }
                    }
                })
            }
        }
        fun waitForFonts() {
            if (!isCurrent(request) || positioned) return
            if (paused) {
                postDelayed({ waitForFonts() }, 250L)
                return
            }
            if (SystemClock.uptimeMillis() >= deadline) {
                position()
                return
            }
            incoming.evaluateJavascript(
                "(function(){ document.documentElement.getBoundingClientRect(); return (document.fonts && document.fonts.status === 'loading') ? 'loading' : 'ready'; })()"
            ) { result ->
                if (!isCurrent(request) || positioned) return@evaluateJavascript
                if (result == "\"loading\"") postDelayed({ waitForFonts() }, 32L)
                else position()
            }
        }
        postDelayed({ position() }, 1_000L)
        incoming.postOnAnimation { waitForFonts() }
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
        releasePending()
        buffers.releaseActive()?.let(destroyContent)
    }
}
