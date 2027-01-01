package com.example.ui

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.view.View
import android.webkit.WebView
import androidx.test.core.app.ApplicationProvider
import com.example.data.prefs.PageTurnStyle
import com.example.ui.components.PageTurnCompositorView
import com.example.ui.components.ReaderChapterSurface
import com.example.ui.components.SnapshotSlot
import com.example.ui.components.TurnDirection
import com.example.ui.components.ViewportSnapshotPool
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class PageTurnCompositorViewRobolectricTest {

    @Test
    fun `snapshot pool reuses matching dimensions and recycles on resize and clear`() {
        val pool = ViewportSnapshotPool(maxDimensionPx = 2048)
        val out1 = pool.acquire(SnapshotSlot.OUTGOING, 360, 640)
        val in1 = pool.acquire(SnapshotSlot.INCOMING, 360, 640)
        assertNotNull(out1)
        assertNotNull(in1)
        assertEquals(2, pool.stats.allocations)

        val out2 = pool.acquire(SnapshotSlot.OUTGOING, 360, 640)
        assertSame(out1, out2)
        assertEquals(1, pool.stats.reuses)

        // Oversized allocation rejected safely
        assertNull(pool.acquire(SnapshotSlot.OUTGOING, 8192, 8192))

        // Resize recycles prior pair before allocating new viewport size
        val outResized = pool.acquire(SnapshotSlot.OUTGOING, 640, 360)
        assertNotNull(outResized)
        assertEquals(2, pool.stats.recycles)
        assertEquals(3, pool.stats.allocations)

        pool.recycleAll()
        assertEquals(0L, pool.stats.activeBytes)
        assertNull(pool.get(SnapshotSlot.OUTGOING))
        assertNull(pool.get(SnapshotSlot.INCOMING))
    }

    @Test
    fun `compositor view renders all page turn styles without throwing and hides when cleared`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val view = PageTurnCompositorView(context)
        view.measure(
            View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
            View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY)
        )
        view.layout(0, 0, 360, 640)
        assertEquals(View.GONE, view.visibility)

        val outBmp = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val inBmp = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.LTGRAY) }
        val target = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(target)

        for (style in PageTurnStyle.entries) {
            for (dir in TurnDirection.entries) {
                view.beginFrame(outBmp, inBmp, style, dir, 0.45f, 0.35f, Color.WHITE, false)
                assertEquals(View.VISIBLE, view.visibility)
                view.draw(canvas)
                view.updateFrame(0.75f, 0.65f)
                view.draw(canvas)
            }
        }
        view.showHeldOutgoing(outBmp, Color.DKGRAY, true)
        assertEquals(View.VISIBLE, view.visibility)
        view.draw(canvas)

        view.clearAndHide()
        assertEquals(View.GONE, view.visibility)
        outBmp.recycle()
        inBmp.recycle()
        target.recycle()
    }

    @Test
    fun `stable footnote geometry passes but flattened snapshot is rejected`() {
        val proof = com.example.ui.components.SnapshotPaintProof(
            page = 5, revision = 8, sequence = 2L, token = "9", width = 294.0, height = 640.0,
            boxes = listOf(com.example.ui.components.SnapshotPaintBox(
                0.07, 0.93, 0.07, 0.23, 0x202018
            ))
        )
        val paper = Color.rgb(240, 230, 211)
        val bitmap = Bitmap.createBitmap(294, 640, Bitmap.Config.ARGB_8888)
        // Simulate the observed block on a normal page, then a 4.2x squashed raster.
        val box = Color.rgb(32, 32, 24)
        fun paint(height: Int) {
            bitmap.eraseColor(paper)
            val row = IntArray(274) { box }
            for (y in 40 until 40 + height) bitmap.setPixels(row, 0, 274, 10, y, 274, 1)
        }
        paint(110)
        assertTrue(proof.matches(bitmap, paper))
        paint(26)
        assertTrue(!proof.matches(bitmap, paper))
        assertTrue(!proof.fits(294, 200))
        bitmap.recycle()
    }

    @Test
    fun `chapter surface preserves held compositor overlay across candidate load and clears on dispose`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        var destroyed = 0
        val surface = ReaderChapterSurface(
            context = context,
            createContent = { WebView(context) },
            destroyContent = { destroyed++ }
        )
        val outBmp = Bitmap.createBitmap(200, 300, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        surface.compositorView.showHeldOutgoing(outBmp, Color.WHITE, false)
        assertEquals(View.VISIBLE, surface.compositorView.visibility)

        val pair = surface.beginLoad(Color.WHITE) {}
        assertNotNull(pair)
        assertEquals(View.VISIBLE, surface.compositorView.visibility)
        // Compositor overlay remains above the loading candidate WebView
        assertTrue(surface.indexOfChild(surface.compositorView) > surface.indexOfChild(pair!!.first))

        surface.dispose()
        assertEquals(View.GONE, surface.compositorView.visibility)
        assertEquals(1, destroyed)
        outBmp.recycle()
    }

    @Test
    fun `native turn controller blocks concurrent queries resets drag progress and fences boundary tokens`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val compositor = PageTurnCompositorView(context).apply {
            measure(
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, 360, 640)
        }
        val evaluated = mutableListOf<String>()
        val pendingCallbacks = mutableListOf<android.webkit.ValueCallback<String>?>()
        val fakeWebView = object : WebView(context) {
            override fun evaluateJavascript(
                script: String,
                resultCallback: android.webkit.ValueCallback<String>?
            ) {
                evaluated.add(script)
                pendingCallbacks.add(resultCallback)
            }
        }.apply {
            left = 0; top = 0; right = 360; bottom = 640
            measure(
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, 360, 640)
            if (width <= 0 || height <= 0) {
                right = 360
                bottom = 640
            }
        }
        val bmp = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val capturer = object : com.example.ui.components.ViewportSnapshotCapturer {
            override fun capture(view: View, paperColor: Int, slot: SnapshotSlot) =
                com.example.ui.components.SnapshotCaptureResult.Success(bmp)
            override fun getCached(slot: SnapshotSlot): Bitmap? = bmp
            override fun recycleAll() {}
            override fun stats() = com.example.ui.components.SnapshotPoolStats()
        }
        var boundaryCalls = 0
        val controller = com.example.ui.components.NativePageTurnController(
            compositorView = compositor,
            capturer = capturer,
            onBoundaryRequested = { boundaryCalls++; true }
        )

        // First startTurn enters async queryInFlight; second rapid startTurn is rejected.
        assertEquals(360, fakeWebView.width)
        assertTrue(
            controller.startTurn(
                webView = fakeWebView,
                direction = TurnDirection.NEXT,
                interactive = true,
                style = PageTurnStyle.CURL_SHADOW,
                speedMs = 260,
                paperColor = Color.WHITE,
                isDarkPaper = false,
                fingerYRatio = 0.5f,
                expectedDocumentToken = 10L,
                presentedChapterToken = 10L,
                isStillValid = { true }
            )
        )
        assertTrue(controller.hasPendingOrActiveTurn)
        assertTrue(
            !controller.startTurn(
                webView = fakeWebView,
                direction = TurnDirection.NEXT,
                interactive = true,
                style = PageTurnStyle.CURL_SHADOW,
                speedMs = 260,
                paperColor = Color.WHITE,
                isDarkPaper = false,
                fingerYRatio = 0.5f,
                expectedDocumentToken = 10L,
                presentedChapterToken = 10L,
                isStillValid = { true }
            )
        )
        assertEquals(1, evaluated.size)

        // Interrupting cancels the in-flight metadata query so stale response is ignored.
        controller.interrupt(com.example.ui.components.EffectiveTurnReason.RESIZED_OR_ROTATED)
        assertTrue(!controller.hasPendingOrActiveTurn)
        pendingCallbacks.single()?.onReceiveValue(
            "\"{\\\"allowed\\\":true,\\\"targetKind\\\":\\\"next-chapter\\\",\\\"targetPageIndex\\\":0,\\\"page\\\":3,\\\"total\\\":4,\\\"layoutRevision\\\":1,\\\"isRtl\\\":false,\\\"isVertical\\\":false,\\\"hasPrev\\\":true,\\\"hasNext\\\":true,\\\"documentToken\\\":\\\"10\\\"}\""
        )
        assertEquals(0, boundaryCalls)

        // Boundary turn fences presented/failed tokens accurately.
        assertTrue(
            controller.startTurn(
                webView = fakeWebView,
                direction = TurnDirection.NEXT,
                interactive = false,
                style = PageTurnStyle.SLIDE,
                speedMs = 240,
                paperColor = Color.WHITE,
                isDarkPaper = false,
                fingerYRatio = 0.5f,
                expectedDocumentToken = 10L,
                presentedChapterToken = 10L,
                isStillValid = { true }
            )
        )
        pendingCallbacks.last()?.onReceiveValue(
            "\"{\\\"allowed\\\":true,\\\"targetKind\\\":\\\"next-chapter\\\",\\\"targetPageIndex\\\":0,\\\"page\\\":3,\\\"total\\\":4,\\\"layoutRevision\\\":1,\\\"isRtl\\\":false,\\\"isVertical\\\":false,\\\"hasPrev\\\":true,\\\"hasNext\\\":true,\\\"documentToken\\\":\\\"10\\\"}\""
        )
        assertEquals(1, boundaryCalls)
        assertTrue(controller.isWaitingForChapterSurface)
        controller.onBoundaryLoadStarted(42L)
        // Stale failure for superseded request token 41 must be ignored.
        controller.onChapterSurfaceFailed(com.example.ui.components.EffectiveTurnReason.SURFACE_TIMEOUT, failedRequestToken = 41L)
        assertTrue(controller.isWaitingForChapterSurface)
        // Matching failure clears the waiting turn cleanly.
        controller.onChapterSurfaceFailed(com.example.ui.components.EffectiveTurnReason.SURFACE_TIMEOUT, failedRequestToken = 42L)
        assertTrue(!controller.isWaitingForChapterSurface)
        // cancelNativeTarget must NOT have been called since stageNativeTarget was never run.
        assertTrue(evaluated.none { it.contains("cancelNativeTarget") })

        bmp.recycle()
    }

    @Test
    fun `failed outgoing capture never calls cancelNativeTarget`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val compositor = PageTurnCompositorView(context)
        val evaluated = mutableListOf<String>()
        val callbacks = mutableListOf<android.webkit.ValueCallback<String>?>()
        val fakeWebView = object : WebView(context) {
            override fun evaluateJavascript(
                script: String,
                resultCallback: android.webkit.ValueCallback<String>?
            ) {
                evaluated.add(script)
                callbacks.add(resultCallback)
            }
        }.apply {
            left = 0; top = 0; right = 360; bottom = 640
            measure(
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, 360, 640)
            if (width <= 0 || height <= 0) {
                right = 360
                bottom = 640
            }
        }
        val failingCapturer = object : com.example.ui.components.ViewportSnapshotCapturer {
            override fun capture(view: View, paperColor: Int, slot: SnapshotSlot) =
                com.example.ui.components.SnapshotCaptureResult.Failure(com.example.ui.components.EffectiveTurnReason.CAPTURE_BLANK)
            override fun getCached(slot: SnapshotSlot): Bitmap? = null
            override fun recycleAll() {}
            override fun stats() = com.example.ui.components.SnapshotPoolStats()
        }
        val controller = com.example.ui.components.NativePageTurnController(
            compositorView = compositor,
            capturer = failingCapturer
        )
        assertTrue(
            controller.startTurn(
                webView = fakeWebView,
                direction = TurnDirection.NEXT,
                interactive = false,
                style = PageTurnStyle.CURL_SHADOW,
                speedMs = 240,
                paperColor = Color.WHITE,
                isDarkPaper = false,
                fingerYRatio = 0.5f,
                expectedDocumentToken = 7L,
                presentedChapterToken = 7L,
                isStillValid = { true }
            )
        )
        callbacks.single()?.onReceiveValue(
            "\"{\\\"allowed\\\":true,\\\"targetKind\\\":\\\"same-chapter\\\",\\\"targetPageIndex\\\":2,\\\"page\\\":1,\\\"total\\\":5,\\\"layoutRevision\\\":3,\\\"isRtl\\\":false,\\\"isVertical\\\":false,\\\"hasPrev\\\":true,\\\"hasNext\\\":true,\\\"documentToken\\\":\\\"7\\\"}\""
        )
        assertTrue(!controller.hasPendingOrActiveTurn)
        assertTrue(evaluated.none { it.contains("cancelNativeTarget") })
    }

    @Test
    fun `instant NONE turn invokes commitNativeTarget once and waits for JS true confirmation`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val compositor = PageTurnCompositorView(context)
        val evaluated = mutableListOf<String>()
        val callbacks = mutableListOf<android.webkit.ValueCallback<String>?>()
        val fakeWebView = object : WebView(context) {
            override fun evaluateJavascript(
                script: String,
                resultCallback: android.webkit.ValueCallback<String>?
            ) {
                evaluated.add(script)
                callbacks.add(resultCallback)
            }
        }.apply {
            left = 0; top = 0; right = 360; bottom = 640
            measure(
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, 360, 640)
            if (width <= 0 || height <= 0) {
                right = 360
                bottom = 640
            }
        }
        val capturer = object : com.example.ui.components.ViewportSnapshotCapturer {
            override fun capture(view: View, paperColor: Int, slot: SnapshotSlot) =
                com.example.ui.components.SnapshotCaptureResult.Failure(com.example.ui.components.EffectiveTurnReason.CAPTURE_UNSUPPORTED)
            override fun getCached(slot: SnapshotSlot): Bitmap? = null
            override fun recycleAll() {}
            override fun stats() = com.example.ui.components.SnapshotPoolStats()
        }
        val telemetry = mutableListOf<com.example.ui.components.TurnTelemetryRecord>()
        val controller = com.example.ui.components.NativePageTurnController(
            compositorView = compositor,
            capturer = capturer,
            onTurnTelemetry = { telemetry.add(it) }
        )

        // 1. Confirmed JS commit emits COMMITTED only once JS returns "true"
        assertTrue(
            controller.startTurn(
                webView = fakeWebView,
                direction = TurnDirection.NEXT,
                interactive = false,
                style = PageTurnStyle.NONE,
                speedMs = 200,
                paperColor = Color.WHITE,
                isDarkPaper = false,
                fingerYRatio = 0.5f,
                expectedDocumentToken = 9L,
                presentedChapterToken = 9L,
                isStillValid = { true }
            )
        )
        callbacks[0]?.onReceiveValue(
            "\"{\\\"allowed\\\":true,\\\"targetKind\\\":\\\"same-chapter\\\",\\\"targetPageIndex\\\":2,\\\"page\\\":1,\\\"total\\\":5,\\\"layoutRevision\\\":4,\\\"isRtl\\\":false,\\\"isVertical\\\":false,\\\"hasPrev\\\":true,\\\"hasNext\\\":true,\\\"documentToken\\\":\\\"9\\\"}\""
        )
        assertEquals(1, evaluated.count { it.contains("commitNativeTarget(2, 4, 1, 1)") })
        assertEquals(0, telemetry.size)
        assertTrue(controller.hasPendingOrActiveTurn)
        callbacks[1]?.onReceiveValue("true")
        assertTrue(!controller.hasPendingOrActiveTurn)
        assertEquals(1, telemetry.size)
        assertEquals(com.example.ui.components.TurnOutcome.COMMITTED, telemetry.single().outcome)
        assertEquals(PageTurnStyle.NONE, telemetry.single().effectiveStyle)
        assertEquals(com.example.ui.components.TurnBackend.NATIVE_INSTANT, telemetry.single().backend)
        assertEquals(2, telemetry.single().toPage)

        // 2. Rejected JS commit (e.g. stale layoutRevision returning false) emits ERROR / TARGET_NOT_READY
        evaluated.clear()
        callbacks.clear()
        telemetry.clear()
        assertTrue(
            controller.startTurn(
                webView = fakeWebView,
                direction = TurnDirection.PREV,
                interactive = false,
                style = PageTurnStyle.NONE,
                speedMs = 200,
                paperColor = Color.WHITE,
                isDarkPaper = false,
                fingerYRatio = 0.5f,
                expectedDocumentToken = 9L,
                presentedChapterToken = 9L,
                isStillValid = { true }
            )
        )
        callbacks[0]?.onReceiveValue(
            "\"{\\\"allowed\\\":true,\\\"targetKind\\\":\\\"same-chapter\\\",\\\"targetPageIndex\\\":0,\\\"page\\\":1,\\\"total\\\":5,\\\"layoutRevision\\\":4,\\\"isRtl\\\":false,\\\"isVertical\\\":false,\\\"hasPrev\\\":true,\\\"hasNext\\\":true,\\\"documentToken\\\":\\\"9\\\"}\""
        )
        assertEquals(1, evaluated.count { it.contains("commitNativeTarget(0, 4, 2, 1)") })
        callbacks[1]?.onReceiveValue("false")
        assertEquals(1, telemetry.size)
        assertEquals(com.example.ui.components.TurnOutcome.ERROR, telemetry.single().outcome)
        assertEquals(com.example.ui.components.EffectiveTurnReason.TARGET_NOT_READY, telemetry.single().reason)
        assertNull(telemetry.single().effectiveStyle)
    }

    @Test
    fun `stageNativeTarget returning false aborts turn cleanly with TARGET_NOT_READY`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val compositor = PageTurnCompositorView(context)
        val evaluated = mutableListOf<String>()
        val callbacks = mutableListOf<android.webkit.ValueCallback<String>?>()
        val fakeWebView = object : WebView(context) {
            override fun evaluateJavascript(
                script: String,
                resultCallback: android.webkit.ValueCallback<String>?
            ) {
                evaluated.add(script)
                callbacks.add(resultCallback)
            }
        }.apply {
            left = 0; top = 0; right = 360; bottom = 640
            measure(
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, 360, 640)
            if (width <= 0 || height <= 0) {
                right = 360
                bottom = 640
            }
        }
        val bmp = Bitmap.createBitmap(360, 640, Bitmap.Config.ARGB_8888).apply { eraseColor(Color.WHITE) }
        val capturer = object : com.example.ui.components.ViewportSnapshotCapturer {
            override fun capture(view: View, paperColor: Int, slot: SnapshotSlot) =
                com.example.ui.components.SnapshotCaptureResult.Success(bmp)
            override fun getCached(slot: SnapshotSlot): Bitmap? = bmp
            override fun recycleAll() {}
            override fun stats() = com.example.ui.components.SnapshotPoolStats()
        }
        val telemetry = mutableListOf<com.example.ui.components.TurnTelemetryRecord>()
        val controller = com.example.ui.components.NativePageTurnController(
            compositorView = compositor,
            capturer = capturer,
            onTurnTelemetry = { telemetry.add(it) }
        )

        assertTrue(
            controller.startTurn(
                webView = fakeWebView,
                direction = TurnDirection.NEXT,
                interactive = false,
                style = PageTurnStyle.CURL_SHADOW,
                speedMs = 240,
                paperColor = Color.WHITE,
                isDarkPaper = false,
                fingerYRatio = 0.5f,
                expectedDocumentToken = 12L,
                presentedChapterToken = 12L,
                isStillValid = { true }
            )
        )
        callbacks[0]?.onReceiveValue(
            "\"{\\\"allowed\\\":true,\\\"targetKind\\\":\\\"same-chapter\\\",\\\"targetPageIndex\\\":2,\\\"page\\\":1,\\\"total\\\":5,\\\"layoutRevision\\\":2,\\\"isRtl\\\":false,\\\"isVertical\\\":false,\\\"hasPrev\\\":true,\\\"hasNext\\\":true,\\\"documentToken\\\":\\\"12\\\"}\""
        )
        assertTrue(evaluated.any { it.contains("stageNativeTarget(2, 2, 1, 1)") })
        callbacks[1]?.onReceiveValue("false")
        assertTrue(controller.hasPendingOrActiveTurn)
        assertEquals(0, telemetry.size)
        assertTrue(evaluated.any { it.contains("cancelNativeTarget(1, 1)") })
        callbacks[2]?.onReceiveValue("false")
        assertTrue(!controller.hasPendingOrActiveTurn)
        assertEquals(View.GONE, compositor.visibility)
        assertEquals(1, telemetry.size)
        assertEquals(com.example.ui.components.TurnOutcome.ERROR, telemetry.single().outcome)
        assertEquals(com.example.ui.components.EffectiveTurnReason.TARGET_NOT_READY, telemetry.single().reason)
        assertTrue(evaluated.any { it.contains("cancelNativeTarget(1, 1)") })
        bmp.recycle()
    }

    @Test
    fun `programmatic turn surfaces explicit rejection reasons on query or guard failures`() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val compositor = PageTurnCompositorView(context)
        val callbacks = mutableListOf<android.webkit.ValueCallback<String>?>()
        val fakeWebView = object : WebView(context) {
            override fun evaluateJavascript(
                script: String,
                resultCallback: android.webkit.ValueCallback<String>?
            ) {
                callbacks.add(resultCallback)
            }
        }
        val controller = com.example.ui.components.NativePageTurnController(compositorView = compositor)
        val reasons = mutableListOf<com.example.ui.components.EffectiveTurnReason>()

        // Zero-width WebView rejects immediately with NOT_DISPLAYED
        assertTrue(
            !controller.startTurn(
                webView = fakeWebView,
                direction = TurnDirection.NEXT,
                interactive = false,
                style = PageTurnStyle.SLIDE,
                speedMs = 240,
                paperColor = Color.WHITE,
                isDarkPaper = false,
                fingerYRatio = 0.5f,
                expectedDocumentToken = 5L,
                presentedChapterToken = 5L,
                isStillValid = { true },
                onRejected = { reasons.add(it) }
            )
        )
        assertEquals(listOf(com.example.ui.components.EffectiveTurnReason.NOT_DISPLAYED), reasons)

        fakeWebView.apply {
            left = 0; top = 0; right = 360; bottom = 640
            measure(
                View.MeasureSpec.makeMeasureSpec(360, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(640, View.MeasureSpec.EXACTLY)
            )
            layout(0, 0, 360, 640)
            if (width <= 0 || height <= 0) {
                right = 360
                bottom = 640
            }
        }

        // Token mismatch rejects with TOKEN_MISMATCH
        reasons.clear()
        callbacks.clear()
        assertTrue(
            controller.startTurn(
                webView = fakeWebView,
                direction = TurnDirection.NEXT,
                interactive = false,
                style = PageTurnStyle.SLIDE,
                speedMs = 240,
                paperColor = Color.WHITE,
                isDarkPaper = false,
                fingerYRatio = 0.5f,
                expectedDocumentToken = 5L,
                presentedChapterToken = 5L,
                isStillValid = { true },
                onRejected = { reasons.add(it) }
            )
        )
        callbacks.last()?.onReceiveValue(
            "\"{\\\"allowed\\\":true,\\\"targetKind\\\":\\\"same-chapter\\\",\\\"targetPageIndex\\\":1,\\\"page\\\":0,\\\"total\\\":4,\\\"layoutRevision\\\":1,\\\"isRtl\\\":false,\\\"isVertical\\\":false,\\\"hasPrev\\\":false,\\\"hasNext\\\":true,\\\"documentToken\\\":\\\"99\\\"}\""
        )
        assertEquals(listOf(com.example.ui.components.EffectiveTurnReason.TOKEN_MISMATCH), reasons)

        // Disallowed turn rejects with TURN_NOT_ALLOWED
        reasons.clear()
        callbacks.clear()
        assertTrue(
            controller.startTurn(
                webView = fakeWebView,
                direction = TurnDirection.PREV,
                interactive = false,
                style = PageTurnStyle.SLIDE,
                speedMs = 240,
                paperColor = Color.WHITE,
                isDarkPaper = false,
                fingerYRatio = 0.5f,
                expectedDocumentToken = 5L,
                presentedChapterToken = 5L,
                isStillValid = { true },
                onRejected = { reasons.add(it) }
            )
        )
        callbacks.last()?.onReceiveValue(
            "\"{\\\"allowed\\\":false,\\\"targetKind\\\":\\\"same-chapter\\\",\\\"targetPageIndex\\\":0,\\\"page\\\":0,\\\"total\\\":4,\\\"layoutRevision\\\":1,\\\"isRtl\\\":false,\\\"isVertical\\\":false,\\\"hasPrev\\\":false,\\\"hasNext\\\":true,\\\"documentToken\\\":\\\"5\\\"}\""
        )
        assertEquals(listOf(com.example.ui.components.EffectiveTurnReason.TURN_NOT_ALLOWED), reasons)
    }
}
