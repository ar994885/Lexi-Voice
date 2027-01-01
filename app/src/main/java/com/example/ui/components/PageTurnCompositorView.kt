package com.example.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.HardwareRenderer
import android.graphics.PixelFormat
import android.graphics.RenderNode
import android.media.ImageReader
import android.os.Build
import android.util.Log
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.os.SystemClock
import android.view.Choreographer
import android.view.View
import android.webkit.WebView
import com.example.data.prefs.PageTurnStyle
import kotlin.math.abs

internal sealed class SnapshotCaptureResult {
    data class Success(val bitmap: Bitmap) : SnapshotCaptureResult()
    data class Failure(val reason: EffectiveTurnReason) : SnapshotCaptureResult()
}

internal interface ViewportSnapshotCapturer {
    fun capture(view: View, paperColor: Int, slot: SnapshotSlot): SnapshotCaptureResult
    fun captureVerified(view: View, paperColor: Int, slot: SnapshotSlot, proof: SnapshotPaintProof?): SnapshotCaptureResult =
        capture(view, paperColor, slot)
    fun getCached(slot: SnapshotSlot): Bitmap?
    fun recycleAll()
    fun stats(): SnapshotPoolStats
}

internal data class SnapshotPaintBox(val left: Double, val right: Double, val top: Double, val bottom: Double, val rgb: Int)
internal data class SnapshotTextAnchor(val left: Double, val top: Double, val bottom: Double, val rgb: Int)
internal data class SnapshotPaintProof(
    val page: Int, val revision: Int, val sequence: Long, val token: String,
    val width: Double, val height: Double, val boxes: List<SnapshotPaintBox>, val positioned: Boolean = true,
    val textAnchors: List<SnapshotTextAnchor> = emptyList()
) {
    fun fits(widthPx: Int, heightPx: Int): Boolean =
        positioned && width > 0 && height > 0 && widthPx > 0 && heightPx > 0 &&
            kotlin.math.abs(widthPx / width - heightPx / height) <= 0.06 * (widthPx / width)

    /** A flattened colored block paints near-paper where the DOM says its opaque background exists. */
    fun matches(bitmap: Bitmap, paperColor: Int): Boolean =
        !bitmap.isRecycled && matchesPixels(bitmap.width, bitmap.height, paperColor, bitmap::getPixel)

    fun matchesPixels(widthPx: Int, heightPx: Int, paperColor: Int, pixelAt: (Int, Int) -> Int): Boolean {
        if (!fits(widthPx, heightPx)) return false
        fun distance(a: Int, b: Int): Int = maxOf(
            kotlin.math.abs(((a ushr 16) and 255) - ((b ushr 16) and 255)),
            kotlin.math.abs(((a ushr 8) and 255) - ((b ushr 8) and 255)),
            kotlin.math.abs((a and 255) - (b and 255))
        )
        for (box in boxes) {
            if (distance(box.rgb, paperColor) < 95) continue
            var emptyRows = 0
            for (fy in doubleArrayOf(0.18, 0.45, 0.72, 0.90)) {
                val y = ((box.top + (box.bottom - box.top) * fy) * heightPx).toInt().coerceIn(0, heightPx - 1)
                var nearPaper = 0
                for (fx in doubleArrayOf(0.0, 0.2, 0.5, 0.8, 1.0)) {
                    val x = ((box.left + (box.right - box.left) * fx) * widthPx).toInt().coerceIn(0, widthPx - 1)
                    val pixel = pixelAt(x, y)
                    if ((pixel ushr 24) < 128 || distance(pixel, paperColor) < 35) nearPaper++
                }
                if (nearPaper >= 4) emptyRows++
            }
            if (emptyRows >= 2) return false
        }
        // A capture may be opaque and have correct box heights, yet re-rasterize
        // every line several percent away from its DOM position. Detect only
        // repeated, directional displacement on well-contrasted ordinary text.
        // Unmeasurable/sparse lines are inconclusive, not grounds for fallback.
        var measured = 0
        var leftDrifts = 0
        var rightDrifts = 0
        val searchPx = (widthPx * 0.065).toInt().coerceAtLeast(8)
        val tolerancePx = (widthPx * 0.018).toInt().coerceAtLeast(4)
        val xStep = (widthPx / 588).coerceAtLeast(1)
        for (anchor in textAnchors.take(8)) {
            if (distance(anchor.rgb, paperColor) < 120) continue
            val expected = (anchor.left * widthPx).toInt()
            val top = (anchor.top * heightPx).toInt().coerceIn(0, heightPx - 1)
            val bottom = (anchor.bottom * heightPx).toInt().coerceIn(0, heightPx - 1)
            val span = bottom - top
            if (span < 8) continue
            val y0 = top + span / 5
            val y1 = bottom - span / 5
            val yStep = (span / 10).coerceAtLeast(1)
            fun matchesInk(x: Int, y: Int): Boolean {
                val pixel = pixelAt(x, y)
                return (pixel ushr 24) >= 128 && distance(pixel, anchor.rgb) < 105 &&
                    distance(pixel, paperColor) > 100
            }
            // A publisher's decorative vertical rule can fall inside the search
            // window and match the ink tolerance on every line of a panel.
            // Such a column is not a glyph edge: it persists above AND below
            // the DOM line bounds. Exclude only continuous rule-like columns;
            // retain the same text displacement threshold for actual glyphs.
            val extension = (span / 3).coerceAtLeast(3)
            val sampleCount = (y1 - y0) / yStep + 1
            fun isContinuousRule(x: Int, inkHits: Int): Boolean {
                if (inkHits * 5 < sampleCount * 4 ||
                    top - extension < 0 || bottom + extension >= heightPx) return false
                for (i in 1..3) {
                    val offset = extension * i / 3
                    if (!matchesInk(x, top - offset) || !matchesInk(x, bottom + offset)) return false
                }
                return true
            }
            var firstInk: Int? = null
            for (x in (expected - searchPx).coerceAtLeast(0)..(expected + searchPx).coerceAtMost(widthPx - 1) step xStep) {
                var inkHits = 0
                for (y in y0..y1 step yStep) {
                    if (matchesInk(x, y)) inkHits++
                }
                if (inkHits >= 2 && !isContinuousRule(x, inkHits)) { firstInk = x; break }
            }
            val actual = firstInk ?: continue
            measured++
            if (actual - expected > tolerancePx) rightDrifts++
            if (expected - actual > tolerancePx) leftDrifts++
        }
        val consistentDrifts = maxOf(leftDrifts, rightDrifts)
        if (measured >= 3 && consistentDrifts >= 3 && consistentDrifts * 4 >= measured * 3) return false
        return true
    }
}

internal enum class SnapshotSlot {
    OUTGOING,
    INCOMING
}

/**
 * Bounded two-slot viewport snapshot pool.
 * Allocates at most viewport-sized ARGB_8888 bitmaps (never full-chapter height),
 * reuses across turns at matching dimensions, and recycles immediately on resize/dispose.
 */
internal class ViewportSnapshotPool(
    private val maxDimensionPx: Int = 4096
) {
    private var outgoing: Bitmap? = null
    private var incoming: Bitmap? = null
    private var widthPx: Int = 0
    private var heightPx: Int = 0
    val stats = SnapshotPoolStats()

    fun acquire(slot: SnapshotSlot, reqWidth: Int, reqHeight: Int): Bitmap? {
        if (reqWidth <= 0 || reqHeight <= 0) return null
        if (reqWidth > maxDimensionPx || reqHeight > maxDimensionPx) return null
        if (widthPx != reqWidth || heightPx != reqHeight) {
            recycleAll()
            widthPx = reqWidth
            heightPx = reqHeight
        }
        val current = when (slot) {
            SnapshotSlot.OUTGOING -> outgoing
            SnapshotSlot.INCOMING -> incoming
        }
        if (current != null && !current.isRecycled &&
            current.width == reqWidth && current.height == reqHeight
        ) {
            stats.onReused()
            return current
        }
        val created = runCatching {
            Bitmap.createBitmap(reqWidth, reqHeight, Bitmap.Config.ARGB_8888)
        }.getOrNull() ?: return null
        val bytes = created.allocationByteCount.toLong()
        stats.onAllocated(bytes)
        when (slot) {
            SnapshotSlot.OUTGOING -> outgoing = created
            SnapshotSlot.INCOMING -> incoming = created
        }
        return created
    }

    fun get(slot: SnapshotSlot): Bitmap? {
        val bmp = when (slot) {
            SnapshotSlot.OUTGOING -> outgoing
            SnapshotSlot.INCOMING -> incoming
        }
        return bmp?.takeIf { !it.isRecycled }
    }

    fun recycleAll() {
        outgoing?.let {
            if (!it.isRecycled) {
                val bytes = it.allocationByteCount.toLong()
                it.recycle()
                stats.onRecycled(bytes)
            }
        }
        incoming?.let {
            if (!it.isRecycled) {
                val bytes = it.allocationByteCount.toLong()
                it.recycle()
                stats.onRecycled(bytes)
            }
        }
        outgoing = null
        incoming = null
        widthPx = 0
        heightPx = 0
    }
}

/**
 * Captures the WebView's own viewport pixels directly (excluding floating Compose
 * toolbars/chrome above it) into a pooled viewport-sized bitmap.
 */
internal class WebViewViewportSnapshotCapturer(
    private val pool: ViewportSnapshotPool = ViewportSnapshotPool()
) : ViewportSnapshotCapturer {
    private val sampleBuffer = IntArray(64)
    private var lastLoggedHardwareBackend: Boolean? = null

    override fun capture(view: View, paperColor: Int, slot: SnapshotSlot): SnapshotCaptureResult =
        captureVerified(view, paperColor, slot, null)

    override fun captureVerified(view: View, paperColor: Int, slot: SnapshotSlot, proof: SnapshotPaintProof?): SnapshotCaptureResult {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0 || !view.isAttachedToWindow) {
            return SnapshotCaptureResult.Failure(EffectiveTurnReason.CAPTURE_UNSUPPORTED)
        }
        if (proof != null && !proof.fits(w, h)) {
            return SnapshotCaptureResult.Failure(EffectiveTurnReason.CAPTURE_GEOMETRY_MISMATCH)
        }
        val bitmap = pool.acquire(slot, w, h)
            ?: return SnapshotCaptureResult.Failure(EffectiveTurnReason.CAPTURE_FAILED)
        fun valid(): Boolean {
            var idx = 0
            for (sy in 0 until 8) {
                val py = ((sy + 0.5f) * h / 8f).toInt().coerceIn(0, h - 1)
                for (sx in 0 until 8) {
                    val px = ((sx + 0.5f) * w / 8f).toInt().coerceIn(0, w - 1)
                    sampleBuffer[idx++] = bitmap.getPixel(px, py)
                }
            }
            return hasVisibleSampleAlpha(sampleBuffer) && (proof == null || proof.matches(bitmap, paperColor))
        }
        val hardware = shouldUseHardwareSnapshot(Build.VERSION.SDK_INT, view.isHardwareAccelerated)
        return try {
            // The software path can produce a geometrically correct, opaque bitmap with
            // malformed glyphs, clipped backgrounds or distorted cover images. The sparse
            // DOM proof cannot reliably distinguish these pixels from the live GPU page.
            // On a hardware-accelerated WebView, use the hardware raster as the primary
            // path for BOTH snapshots. Never accept an unproven software substitute after
            // a hardware failure; the controller already has an explicit safe fallback.
            bitmap.eraseColor(Color.TRANSPARENT)
            val captured = when {
                hardware && Build.VERSION.SDK_INT >= 29 -> captureHardware(view, bitmap)
                else -> {
                    val canvas = Canvas(bitmap)
                    canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
                    view.draw(canvas)
                    true
                }
            }
            if (captured && valid()) {
                if (lastLoggedHardwareBackend != hardware) {
                    lastLoggedHardwareBackend = hardware
                    Log.d("LexiReaderRender", "native snapshot backend: " +
                        (if (hardware) "hardware" else "legacy software"))
                }
                SnapshotCaptureResult.Success(bitmap)
            } else {
                Log.w("LexiReaderRender", "native snapshot rejected: " +
                    (if (hardware) "hardware" else "legacy software") + " paint failed validation")
                SnapshotCaptureResult.Failure(EffectiveTurnReason.CAPTURE_GEOMETRY_MISMATCH)
            }
        } catch (_: Throwable) {
            SnapshotCaptureResult.Failure(if (hardware) EffectiveTurnReason.CAPTURE_GEOMETRY_MISMATCH
                else EffectiveTurnReason.CAPTURE_FAILED)
        }
    }

    // A hardware RecordingCanvas avoids reusing software-painted multicolumn
    // fragments and is consistent with the hardware-accelerated live WebView.
    @android.annotation.TargetApi(29)
    private fun captureHardware(view: View, target: Bitmap): Boolean {
        val width = target.width
        val height = target.height
        var reader: ImageReader? = null
        var renderer: HardwareRenderer? = null
        return try {
            val images = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2)
            reader = images
            val hw = HardwareRenderer()
            renderer = hw
            hw.setOpaque(false)
            hw.setSurface(images.surface)
            val node = RenderNode("LexiViewportCapture")
            node.setPosition(0, 0, width, height)
            val canvas = node.beginRecording(width, height)
            try {
                canvas.translate(-view.scrollX.toFloat(), -view.scrollY.toFloat())
                view.draw(canvas)
            } finally {
                node.endRecording()
            }
            hw.setContentRoot(node)
            val sync = hw.createRenderRequest().setWaitForPresent(true).syncAndDraw()
            val errors = HardwareRenderer.SYNC_FRAME_DROPPED or HardwareRenderer.SYNC_CONTEXT_IS_STOPPED or
                HardwareRenderer.SYNC_LOST_SURFACE_REWARD_IF_FOUND
            if (sync and errors != 0) return false
            val image = images.acquireLatestImage() ?: return false
            image.use {
                val plane = it.planes.singleOrNull() ?: return false
                if (plane.pixelStride != 4) return false
                val bytes = plane.buffer
                val row = ByteArray(width * 4)
                val colors = IntArray(width)
                for (y in 0 until height) {
                    val offset = y * plane.rowStride
                    if (offset + row.size > bytes.limit()) return false
                    bytes.position(offset)
                    bytes.get(row)
                    for (x in 0 until width) {
                        val i = x * 4
                        colors[x] = Color.argb(row[i + 3].toInt() and 255,
                            row[i].toInt() and 255, row[i + 1].toInt() and 255, row[i + 2].toInt() and 255)
                    }
                    target.setPixels(colors, 0, width, 0, y, width, 1)
                }
            }
            true
        } catch (_: Throwable) {
            false
        } finally {
            renderer?.destroy()
            reader?.close()
        }
    }

    override fun getCached(slot: SnapshotSlot): Bitmap? = pool.get(slot)

    override fun recycleAll() {
        pool.recycleAll()
    }

    override fun stats(): SnapshotPoolStats = pool.stats
}

/**
 * Hardware-accelerated native page-turn compositor overlay.
 *
 * Renders genuine Curl fold/back-face/shadow/shading, Slide, Cover, Shift, and Fade
 * animations strictly from pooled viewport snapshots over the real staged WebView.
 * Runs a single Choreographer frame loop during settle animations with zero per-frame
 * allocations or JS bridge calls. Stays GONE while idle.
 */
internal class PageTurnCompositorView(context: Context) : View(context) {
    private var outgoingBitmap: Bitmap? = null
    private var incomingBitmap: Bitmap? = null
    private var style: PageTurnStyle = PageTurnStyle.CURL_SHADOW
    private var direction: TurnDirection = TurnDirection.NEXT
    private var progress: Float = 0f
    private var fingerYRatio: Float = 0.56f
    private var paperColor: Int = Color.WHITE
    private var isDarkPaper: Boolean = false
    private var holdingOutgoingOnly: Boolean = false

    // Reusable drawing primitives (zero per-frame allocations)
    private val bitmapPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val flapBackPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val ghostPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val shadePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val creaseEdgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        strokeWidth = 2f * context.resources.displayMetrics.density
        this.style = Paint.Style.STROKE
    }
    private val frontPath = Path()
    private val revealPath = Path()
    private val flapPath = Path()
    private val mirrorMatrix = Matrix()
    private val dstRect = RectF()
    private var cachedShadeWidth = -1f
    private var cachedShadeDir: TurnDirection? = null
    private var cachedShadeDark: Boolean? = null
    private var cachedFlapShader: LinearGradient? = null
    private var cachedShadowWidth = -1f
    private var cachedShadowDir: TurnDirection? = null
    private var cachedShadowShader: LinearGradient? = null

    // Single Choreographer settle loop state
    private val choreographer = Choreographer.getInstance()
    private var animating = false
    private var animStartMs = 0L
    private var animDurationMs = 240L
    private var animStartProgress = 0f
    private var animTargetProgress = 1f
    private var onFrameTick: ((Float) -> Unit)? = null
    private var onAnimComplete: (() -> Unit)? = null

    private val frameCallback = object : Choreographer.FrameCallback {
        override fun doFrame(frameTimeNanos: Long) {
            if (!animating) return
            val elapsed = (SystemClock.uptimeMillis() - animStartMs).coerceAtLeast(0L)
            val t = if (animDurationMs <= 0L) 1f else (elapsed.toFloat() / animDurationMs.toFloat()).coerceIn(0f, 1f)
            val eased = easeOutCubic(t)
            progress = animStartProgress + (animTargetProgress - animStartProgress) * eased
            onFrameTick?.invoke(progress)
            invalidate()
            if (t < 1f) {
                choreographer.postFrameCallback(this)
            } else {
                animating = false
                val done = onAnimComplete
                onAnimComplete = null
                onFrameTick = null
                done?.invoke()
            }
        }
    }

    init {
        visibility = GONE
        isClickable = false
        isFocusable = false
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun showHeldOutgoing(
        outgoing: Bitmap,
        paperBg: Int,
        darkPaper: Boolean
    ) {
        stopAnimation()
        outgoingBitmap = outgoing
        incomingBitmap = null
        holdingOutgoingOnly = true
        paperColor = paperBg
        isDarkPaper = darkPaper
        progress = 0f
        visibility = VISIBLE
        bringToFront()
        invalidate()
    }

    fun beginFrame(
        outgoing: Bitmap,
        incoming: Bitmap,
        turnStyle: PageTurnStyle,
        turnDirection: TurnDirection,
        initialProgress: Float,
        fingerY: Float,
        paperBg: Int,
        darkPaper: Boolean
    ) {
        stopAnimation()
        outgoingBitmap = outgoing
        incomingBitmap = incoming
        style = turnStyle
        direction = turnDirection
        progress = initialProgress.coerceIn(0f, 1f)
        fingerYRatio = fingerY.coerceIn(0.05f, 0.95f)
        paperColor = paperBg
        isDarkPaper = darkPaper
        holdingOutgoingOnly = false
        visibility = VISIBLE
        bringToFront()
        invalidate()
    }

    fun updateFrame(newProgress: Float, newFingerY: Float) {
        if (holdingOutgoingOnly) return
        progress = newProgress.coerceIn(0f, 1f)
        fingerYRatio = newFingerY.coerceIn(0.05f, 0.95f)
        invalidate()
    }

    fun animateSettle(
        targetProgress: Float,
        durationMs: Long,
        onTick: (Float) -> Unit,
        onComplete: () -> Unit
    ) {
        stopAnimation()
        animStartProgress = progress
        animTargetProgress = targetProgress.coerceIn(0f, 1f)
        animDurationMs = durationMs.coerceAtLeast(120L)
        animStartMs = SystemClock.uptimeMillis()
        onFrameTick = onTick
        onAnimComplete = onComplete
        animating = true
        visibility = VISIBLE
        bringToFront()
        choreographer.postFrameCallback(frameCallback)
    }

    fun stopAnimation() {
        if (animating) {
            animating = false
            choreographer.removeFrameCallback(frameCallback)
        }
        onFrameTick = null
        onAnimComplete = null
    }

    fun clearAndHide() {
        stopAnimation()
        outgoingBitmap = null
        incomingBitmap = null
        holdingOutgoingOnly = false
        progress = 0f
        visibility = GONE
    }

    override fun onDetachedFromWindow() {
        stopAnimation()
        super.onDetachedFromWindow()
    }

    override fun onDraw(canvas: Canvas) {
        val w = width.toFloat()
        val h = height.toFloat()
        if (w <= 0f || h <= 0f) return
        val outBmp = outgoingBitmap ?: return
        if (outBmp.isRecycled) return

        // Never geometrically stretch a viewport snapshot. A size change must be
        // interrupted by the owner, or use the actual retained WebView instead.
        if (outBmp.width != width || outBmp.height != height) return
        dstRect.set(0f, 0f, w, h)
        if (holdingOutgoingOnly) {
            canvas.drawColor(paperColor)
            canvas.drawBitmap(outBmp, null, dstRect, bitmapPaint)
            return
        }
        val inBmp = incomingBitmap ?: return
        if (inBmp.isRecycled || inBmp.width != width || inBmp.height != height) return

        if (progress <= 0f || progress >= 1f) {
            canvas.drawBitmap(if (progress >= 1f) inBmp else outBmp, null, dstRect, bitmapPaint)
            return
        }
        when (style) {
            PageTurnStyle.CURL_SHADOW -> drawCurl(canvas, outBmp, inBmp, w, h)
            PageTurnStyle.SLIDE -> drawSlide(canvas, outBmp, inBmp, w, h)
            PageTurnStyle.COVER -> drawCover(canvas, outBmp, inBmp, w, h)
            PageTurnStyle.SHIFT -> drawShift(canvas, outBmp, inBmp, w, h)
            PageTurnStyle.FADE -> drawFade(canvas, outBmp, inBmp, w, h)
            PageTurnStyle.NONE -> canvas.drawBitmap(inBmp, null, dstRect, bitmapPaint)
        }
    }

    private fun drawSlide(canvas: Canvas, outBmp: Bitmap, inBmp: Bitmap, w: Float, h: Float) {
        val p = progress
        val isNext = direction == TurnDirection.NEXT
        val outDx = if (isNext) -p * w else p * w
        val inDx = if (isNext) (1f - p) * w else (p - 1f) * w
        canvas.drawColor(paperColor)
        canvas.save()
        canvas.translate(inDx, 0f)
        canvas.drawBitmap(inBmp, null, dstRect, bitmapPaint)
        canvas.restore()
        canvas.save()
        canvas.translate(outDx, 0f)
        canvas.drawBitmap(outBmp, null, dstRect, bitmapPaint)
        canvas.restore()
    }

    private fun drawCover(canvas: Canvas, outBmp: Bitmap, inBmp: Bitmap, w: Float, h: Float) {
        val p = progress
        val isNext = direction == TurnDirection.NEXT
        val outDx = if (isNext) -p * w else p * w
        canvas.drawColor(paperColor)
        canvas.drawBitmap(inBmp, null, dstRect, bitmapPaint)
        // Subtle directional edge shadow cast by outgoing sheet onto revealed page
        val shadowW = 36f * resources.displayMetrics.density
        val shadowEdgeX = if (isNext) outDx + w else outDx
        shadowPaint.shader = getOrBuildShadowShader(direction, shadowW)
        shadowPaint.alpha = (160f * (1f - p * 0.65f)).toInt().coerceIn(0, 255)
        canvas.save()
        if (isNext) {
            canvas.translate(shadowEdgeX, 0f)
            canvas.drawRect(0f, 0f, shadowW, h, shadowPaint)
        } else {
            canvas.translate(shadowEdgeX - shadowW, 0f)
            canvas.drawRect(0f, 0f, shadowW, h, shadowPaint)
        }
        canvas.restore()

        canvas.save()
        canvas.translate(outDx, 0f)
        canvas.drawBitmap(outBmp, null, dstRect, bitmapPaint)
        canvas.restore()
    }

    private fun drawShift(canvas: Canvas, outBmp: Bitmap, inBmp: Bitmap, w: Float, h: Float) {
        val p = progress
        val isNext = direction == TurnDirection.NEXT
        val outDx = if (isNext) -p * w else p * w
        val scale = 0.94f + 0.06f * p
        canvas.drawColor(paperColor)
        canvas.save()
        canvas.scale(scale, scale, w / 2f, h / 2f)
        canvas.drawBitmap(inBmp, null, dstRect, bitmapPaint)
        canvas.restore()
        // Subtle depth scrim fading out as incoming page rises into view
        shadePaint.shader = null
        shadePaint.color = Color.BLACK
        shadePaint.alpha = ((1f - p) * 70f).toInt().coerceIn(0, 255)
        canvas.drawRect(0f, 0f, w, h, shadePaint)

        canvas.save()
        canvas.translate(outDx, 0f)
        canvas.drawBitmap(outBmp, null, dstRect, bitmapPaint)
        canvas.restore()
    }

    private fun drawFade(canvas: Canvas, outBmp: Bitmap, inBmp: Bitmap, w: Float, h: Float) {
        val p = progress
        canvas.drawColor(paperColor)
        bitmapPaint.alpha = (p * 255f).toInt().coerceIn(0, 255)
        canvas.drawBitmap(inBmp, null, dstRect, bitmapPaint)
        bitmapPaint.alpha = ((1f - p) * 255f).toInt().coerceIn(0, 255)
        canvas.drawBitmap(outBmp, null, dstRect, bitmapPaint)
        bitmapPaint.alpha = 255
    }

    private fun drawCurl(canvas: Canvas, outBmp: Bitmap, inBmp: Bitmap, w: Float, h: Float) {
        val g = computeNativeCurlGeometry(direction, progress, fingerYRatio, w, h)
        val isNext = direction == TurnDirection.NEXT

        canvas.drawColor(paperColor)

        // 1. Build revealed incoming page polygon (behind the curling sheet)
        revealPath.reset()
        if (isNext) {
            revealPath.moveTo(g.topFoldX.coerceAtLeast(0f), 0f)
            revealPath.lineTo(w, 0f)
            revealPath.lineTo(w, h)
            revealPath.lineTo(g.bottomFoldX.coerceAtLeast(0f), h)
        } else {
            revealPath.moveTo(0f, 0f)
            revealPath.lineTo(g.topFoldX.coerceAtMost(w), 0f)
            revealPath.lineTo(g.bottomFoldX.coerceAtMost(w), h)
            revealPath.lineTo(0f, h)
        }
        revealPath.close()

        canvas.save()
        canvas.clipPath(revealPath)
        canvas.drawBitmap(inBmp, null, dstRect, bitmapPaint)
        // Cast crease shadow onto the revealed incoming page
        val shadowW = (w * 0.14f).coerceAtLeast(28f)
        shadowPaint.shader = getOrBuildShadowShader(direction, shadowW)
        shadowPaint.alpha = (g.shadowOpacity * 255f).toInt().coerceIn(0, 255)
        canvas.save()
        val midFoldX = (g.topFoldX + g.bottomFoldX) * 0.5f
        canvas.translate(if (isNext) midFoldX else midFoldX - shadowW, 0f)
        canvas.rotate(g.shadowAngleDeg, if (isNext) 0f else shadowW, h * 0.5f)
        canvas.drawRect(0f, -h * 0.25f, shadowW, h * 1.25f, shadowPaint)
        canvas.restore()
        canvas.restore()

        // 2. Build outgoing front page polygon clipped along the moving diagonal crease
        frontPath.reset()
        if (isNext) {
            frontPath.moveTo(0f, 0f)
            frontPath.lineTo(g.topFoldX, 0f)
            frontPath.lineTo(g.bottomFoldX, h)
            frontPath.lineTo(0f, h)
        } else {
            frontPath.moveTo(g.topFoldX, 0f)
            frontPath.lineTo(w, 0f)
            frontPath.lineTo(w, h)
            frontPath.lineTo(g.bottomFoldX, h)
        }
        frontPath.close()

        canvas.save()
        canvas.clipPath(frontPath)
        canvas.drawBitmap(outBmp, null, dstRect, bitmapPaint)
        canvas.restore()

        // 3. Draw curled paper back-face flap with mirrored ghost text & cylindrical shading
        val flapSpan = abs(g.flapMaxX - g.flapMinX)
        if (flapSpan > 1f) {
            flapPath.reset()
            flapPath.moveTo(g.topFoldX, 0f)
            flapPath.lineTo(g.flapOuterTopX, 0f)
            flapPath.lineTo(g.flapOuterBottomX, h)
            flapPath.lineTo(g.bottomFoldX, h)
            flapPath.close()

            canvas.save()
            canvas.clipPath(flapPath)
            flapBackPaint.color = if (isDarkPaper) 0xFF232730.toInt() else 0xFFF4EDE0.toInt()
            canvas.drawRect(g.flapMinX - 4f, 0f, g.flapMaxX + 4f, h, flapBackPaint)

            // Mirrored ghost content reflected symmetrically across the fold crease
            val midFoldXFlap = (g.topFoldX + g.bottomFoldX) * 0.5f
            mirrorMatrix.reset()
            mirrorMatrix.setScale(-1f, 1f)
            mirrorMatrix.postTranslate(2f * midFoldXFlap, 0f)
            ghostPaint.alpha = if (isDarkPaper) 46 else 56
            canvas.drawBitmap(outBmp, mirrorMatrix, ghostPaint)

            // Cylindrical lighting gradient in local [0, flapSpan] coordinates translated to the moving fold
            shadePaint.shader = getOrBuildFlapShader(flapSpan, direction, isDarkPaper)
            shadePaint.alpha = 255
            canvas.save()
            canvas.translate(g.flapMinX, 0f)
            canvas.drawRect(0f, 0f, flapSpan, h, shadePaint)
            canvas.restore()
            canvas.restore()

            // Crisp fold spine edge highlight
            creaseEdgePaint.color = if (isDarkPaper) 0x66FFFFFF else 0x44000000
            canvas.drawLine(g.spineLineStartX, 0f, g.spineLineEndX, h, creaseEdgePaint)
        }
    }

    private fun getOrBuildShadowShader(dir: TurnDirection, width: Float): LinearGradient {
        val safeW = width.coerceAtLeast(1f)
        if (cachedShadowDir == dir && abs(cachedShadowWidth - safeW) < 1f && cachedShadowShader != null) {
            return cachedShadowShader!!
        }
        val colors = if (dir == TurnDirection.NEXT) {
            intArrayOf(0xB0000000.toInt(), 0x48000000, 0x00000000)
        } else {
            intArrayOf(0x00000000, 0x48000000, 0xB0000000.toInt())
        }
        val grad = LinearGradient(0f, 0f, safeW, 0f, colors, floatArrayOf(0f, 0.42f, 1f), Shader.TileMode.CLAMP)
        cachedShadowDir = dir
        cachedShadowWidth = safeW
        cachedShadowShader = grad
        return grad
    }

    private fun getOrBuildFlapShader(span: Float, dir: TurnDirection, dark: Boolean): LinearGradient {
        val safeSpan = span.coerceAtLeast(1f)
        if (abs(cachedShadeWidth - safeSpan) < 2f && cachedShadeDir == dir && cachedShadeDark == dark && cachedFlapShader != null) {
            return cachedFlapShader!!
        }
        val x0 = if (dir == TurnDirection.NEXT) 0f else safeSpan
        val x1 = if (dir == TurnDirection.NEXT) safeSpan else 0f
        val colors = if (dark) {
            intArrayOf(0xA6000000.toInt(), 0xD1242936.toInt(), 0x705C667A, 0x38FFFFFF, 0xC7000000.toInt())
        } else {
            intArrayOf(0x38000000, 0xD6EEE5D3.toInt(), 0xEBFFFFFF.toInt(), 0x47000000)
        }
        val stops = if (dark) {
            floatArrayOf(0f, 0.32f, 0.68f, 0.86f, 1f)
        } else {
            floatArrayOf(0f, 0.36f, 0.78f, 1f)
        }
        val grad = LinearGradient(x0, 0f, x1, 0f, colors, stops, Shader.TileMode.CLAMP)
        cachedShadeWidth = safeSpan
        cachedShadeDir = dir
        cachedShadeDark = dark
        cachedFlapShader = grad
        return grad
    }
}
