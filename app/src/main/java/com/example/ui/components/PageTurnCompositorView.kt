package com.example.ui.components

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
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
    fun getCached(slot: SnapshotSlot): Bitmap?
    fun recycleAll()
    fun stats(): SnapshotPoolStats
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

    override fun capture(view: View, paperColor: Int, slot: SnapshotSlot): SnapshotCaptureResult {
        val w = view.width
        val h = view.height
        if (w <= 0 || h <= 0 || !view.isAttachedToWindow) {
            return SnapshotCaptureResult.Failure(EffectiveTurnReason.CAPTURE_UNSUPPORTED)
        }
        val bitmap = pool.acquire(slot, w, h)
            ?: return SnapshotCaptureResult.Failure(EffectiveTurnReason.CAPTURE_FAILED)
        return try {
            bitmap.eraseColor(paperColor)
            val canvas = Canvas(bitmap)
            // Keep view coordinates aligned with the visible viewport even if a native scroll exists.
            val scrollX = view.scrollX
            val scrollY = view.scrollY
            if (scrollX != 0 || scrollY != 0) {
                canvas.translate(-scrollX.toFloat(), -scrollY.toFloat())
            }
            view.draw(canvas)
            // Validate captured pixels using a bounded 8x8 stride sample.
            var idx = 0
            for (sy in 0 until 8) {
                val py = ((sy + 0.5f) * h / 8f).toInt().coerceIn(0, h - 1)
                for (sx in 0 until 8) {
                    val px = ((sx + 0.5f) * w / 8f).toInt().coerceIn(0, w - 1)
                    sampleBuffer[idx++] = bitmap.getPixel(px, py)
                }
            }
            if (!hasVisibleSampleAlpha(sampleBuffer)) {
                SnapshotCaptureResult.Failure(EffectiveTurnReason.CAPTURE_BLANK)
            } else {
                SnapshotCaptureResult.Success(bitmap)
            }
        } catch (_: Throwable) {
            SnapshotCaptureResult.Failure(EffectiveTurnReason.CAPTURE_FAILED)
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

        dstRect.set(0f, 0f, w, h)
        if (holdingOutgoingOnly) {
            canvas.drawColor(paperColor)
            canvas.drawBitmap(outBmp, null, dstRect, bitmapPaint)
            return
        }
        val inBmp = incomingBitmap ?: return
        if (inBmp.isRecycled) return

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
