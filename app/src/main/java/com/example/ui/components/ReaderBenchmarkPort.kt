package com.example.ui.components

import android.os.SystemClock
import android.webkit.WebView
import com.example.data.prefs.PageTurnStyle
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume
import kotlin.math.abs

/** A single presented document's command/completion port, only installed on benchmark surfaces. */
class ReaderBenchmarkPort internal constructor(
    private val view: WebView,
    private val documentToken: Long,
    private val current: () -> Boolean,
    private val paged: Boolean
) {
    internal data class Position(
        val page: Int, val total: Int, val revision: Long, val style: String?,
        val writingMode: String, val direction: String, val scrollY: Int,
        val scrollable: Boolean
    )

    internal data class Action(
        val outcome: String, val reason: String? = null,
        val from: Int? = null, val to: Int? = null,
        val effectiveStyle: String? = null, val backend: String? = null,
        val completionMs: Double? = null, val commitMs: Double? = null, val readyMs: Double? = null,
        val clonePreparationMs: Double? = null
    )

    private data class Pending(val id: String, val result: CompletableDeferred<JSONObject>)
    private var pending: Pending? = null

    internal fun onPagedTurnResult(payload: String) {
        if (!current()) return
        val waiting = pending ?: return
        val event = runCatching { JSONObject(payload) }.getOrNull() ?: return
        if (event.optString("id") != waiting.id || event.optString("token") != documentToken.toString()) return
        waiting.result.complete(event)
    }

    private fun nowMs(): Double = SystemClock.elapsedRealtimeNanos() / 1_000_000.0

    private suspend fun evaluate(script: String): Any? = withTimeoutOrNull(1500) {
        suspendCancellableCoroutine { continuation ->
            if (!current()) { continuation.resume(null); return@suspendCancellableCoroutine }
            try {
                view.evaluateJavascript(script) { raw ->
                    if (continuation.isActive) continuation.resume(
                        if (current() && raw != null) runCatching { JSONTokener(raw).nextValue() }.getOrNull() else null
                    )
                }
            } catch (_: RuntimeException) { if (continuation.isActive) continuation.resume(null) }
        }
    }

    internal suspend fun position(): Position? {
        val obj = evaluate("""
            (function(){
              var m=document.head&&document.head.querySelector('meta[name="lexi-chapter-load"]');
              var h=getComputedStyle(document.documentElement), b=getComputedStyle(document.body);
              var wm=/vertical|sideways/.test(b.writingMode)?b.writingMode:h.writingMode;
              var dr=b.direction==='rtl'?'rtl':h.direction;
              return {token:m?m.content:'',writingMode:wm,direction:dr,
                paged:window.LexiPaged?window.LexiPaged.getState():null};
            })()
        """.trimIndent()) as? JSONObject ?: return null
        if (obj.optString("token") != documentToken.toString() || !current()) return null
        val state = obj.optJSONObject("paged")
        if (paged && (state == null || !state.optBoolean("enabled"))) return null
        return Position(
            state?.optInt("page") ?: 0, state?.optInt("total") ?: 0,
            state?.optLong("layoutRevision") ?: 0, state?.optString("style"),
            obj.optString("writingMode"), obj.optString("direction"), view.scrollY,
            view.canScrollVertically(1) || view.canScrollVertically(-1)
        )
    }

    internal fun canScroll(direction: Int): Boolean = current() && view.canScrollVertically(direction)

    /** Wait until the WebView's next draw is guaranteed to contain the committed DOM. */
    private suspend fun visualReady(): Boolean = withTimeoutOrNull(1500) {
        suspendCancellableCoroutine { continuation ->
            if (!current()) { continuation.resume(false); return@suspendCancellableCoroutine }
            try {
                view.postVisualStateCallback(System.nanoTime(), object : WebView.VisualStateCallback() {
                    override fun onComplete(requestId: Long) {
                        if (!continuation.isActive) return
                        // Same two animation-frame opportunity used by chapter presentation.
                        view.postOnAnimation {
                            view.postOnAnimation {
                                if (continuation.isActive) continuation.resume(current() && view.isShown)
                            }
                        }
                    }
                })
            } catch (_: RuntimeException) { if (continuation.isActive) continuation.resume(false) }
        }
    } ?: false

    internal suspend fun turn(direction: Int, style: PageTurnStyle?): Action {
        val before = position() ?: return Action("error", "STALE_OR_UNAVAILABLE_DOCUMENT")
        if (!before.writingMode.startsWith("horizontal")) return Action("unsupported", "VERTICAL_OR_SIDEWAYS_ROOT")
        if (paged && before.direction == "rtl") return Action("unsupported", "RTL_PAGINATION_NOT_SUPPORTED_BY_CANDIDATE")
        if (!paged) return scroll(direction, before.scrollY)
        val expected = style?.name ?: return Action("error", "MISSING_STYLE")
        if (before.style != expected) return Action("error", "STYLE_NOT_READY")
        if (before.page + direction !in 0 until before.total) return Action("unsupported", "NO_INTERIOR_PAGE")
        val id = System.nanoTime().toString()
        val wait = Pending(id, CompletableDeferred())
        pending = wait
        val start = nowMs()
        try {
            val acceptance = evaluate(
                "window.LexiPaged && window.LexiPaged.benchmarkFlip(" +
                    "${JSONObject.quote(id)},$direction,${JSONObject.quote(expected)}," +
                    "${JSONObject.quote(documentToken.toString())},${before.revision});"
            )
            if (acceptance == null) return Action("timeout", "DISPATCH_NO_RESPONSE")
            if (acceptance != "ACCEPTED") return Action("error", acceptance.toString())
            val event = withTimeoutOrNull(3500) { wait.result.await() }
                ?: return Action("timeout", "REAL_COMMIT_NOT_OBSERVED")
            val committed = nowMs()
            if (!event.optBoolean("committed") || event.optInt("page") != before.page + direction ||
                event.optInt("from") != before.page || event.optLong("revision") != before.revision)
                return Action("error", event.optString("reason", "PAGE_OR_REVISION_CHANGED"))
            val renderer = event.optJSONObject("renderer") ?: return Action("error", "NO_EFFECTIVE_RENDERER_EVIDENCE")
            val effective = renderer.optString("effective")
            val backend = renderer.optString("backend")
            if (backend.isBlank() || effective.isBlank() || renderer.optString("selected") != expected)
                return Action("error", "INVALID_RENDERER_EVIDENCE")
            if (!visualReady()) return Action("timeout", "COMMIT_NOT_VISUALLY_READY")
            val ready = nowMs()
            val after = position() ?: return Action("error", "DOCUMENT_CHANGED_AFTER_COMMIT")
            if (after.page != before.page + direction || after.revision != before.revision)
                return Action("error", "PAGE_CHANGED_AFTER_COMMIT")
            val reason = if (effective != expected) renderer.optString("reason", "STYLE_FALLBACK") else null
            return Action(
                if (reason == null) "committed" else "unsupported", reason,
                before.page, after.page, effective, backend, completionMs = ready - start,
                commitMs = committed - start, readyMs = ready - committed,
                clonePreparationMs = event.optDouble("clonePreparationMs", Double.NaN).takeIf { it.isFinite() }
            )
        } finally {
            if (pending === wait) pending = null
        }
    }

    private suspend fun scroll(direction: Int, from: Int): Action {
        if (!canScroll(direction)) return Action("unsupported", "NO_SCROLL_DISTANCE")
        val start = nowMs()
        // Same production step as the Flow volume-key path, not an artificial offset jump.
        val accepted = evaluate(buildFlowPageStepScript(view.height, direction))
        if (accepted != true) return Action("error", "SCROLL_DISPATCH_REJECTED")
        var last = from
        var lastChange = nowMs()
        val settled = withTimeoutOrNull(3500) {
            while (current()) {
                delay(40)
                val position = view.scrollY
                if (position != last) {
                    lastChange = nowMs()
                    last = position
                }
                if (last != from && nowMs() - lastChange >= 150) return@withTimeoutOrNull true
            }
            false
        }
        if (settled != true) return Action("timeout", "SCROLL_POSITION_NOT_SETTLED")
        val commit = nowMs()
        if ((last - from) * direction <= 0 || abs(last - from) < 2)
            return Action("error", "SCROLL_MOVED_WRONG_DIRECTION")
        if (!visualReady()) return Action("timeout", "SCROLL_NOT_VISUALLY_READY")
        if (view.scrollY != last) return Action("error", "SCROLL_CHANGED_AFTER_SETTLE")
        return Action("committed", from = from, to = last, backend = "FLOW_SCROLLER",
            completionMs = nowMs() - start, commitMs = commit - start, readyMs = nowMs() - commit)
    }
}

/** Native volume step and benchmark use the same smooth-scroll operation. */
internal fun buildFlowPageStepScript(viewHeightPx: Int, direction: Int): String =
    "(function(){window.scrollBy({top: ${(viewHeightPx * 0.85f).toInt() * direction}, behavior: 'smooth'});return true;})()"
