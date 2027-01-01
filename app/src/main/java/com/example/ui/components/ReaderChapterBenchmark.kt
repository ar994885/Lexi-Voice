package com.example.ui.components

import android.os.SystemClock
import android.view.Window
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.example.data.db.BookmarkEntity
import com.example.data.prefs.forReaderDocument
import com.example.epub.EpubParser
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

internal data class ReaderChapterTrial(val from: Int, val to: Int, val prepared: Boolean) {
    val direction: Int get() = to - from
}

/** Bounded, real adjacent chapter pair; both directions and both cache conditions. */
internal fun readerChapterTrials(chapter: Int, count: Int): List<ReaderChapterTrial> {
    if (chapter !in 0 until count || count < 2) return emptyList()
    val other = if (chapter < count - 1) chapter + 1 else chapter - 1
    return listOf(
        ReaderChapterTrial(chapter, other, false), ReaderChapterTrial(other, chapter, false),
        ReaderChapterTrial(chapter, other, true), ReaderChapterTrial(other, chapter, true)
    )
}

internal fun chapterBoundaryReceiptMatches(
    expectedSource: Int, expectedDirection: Int, expectedToken: Long,
    actualSource: Int, actualDirection: Int, actualToken: Long?
): Boolean = expectedDirection in setOf(-1, 1) && actualSource == expectedSource &&
    actualDirection == expectedDirection && actualToken == expectedToken

private fun nowNs() = SystemClock.elapsedRealtimeNanos()
private fun elapsedMs(start: Long, end: Long = nowNs()) = (end - start) / 1_000_000.0

private fun ReaderBenchmarkPort.Position.json() = JSONObject()
    .put("page", page).put("totalPages", total).put("layoutRevision", revision)
    .put("writingMode", writingMode).put("direction", direction)
    .put("scrollYPx", scrollY).put("scrollCssY", scrollCssY ?: JSONObject.NULL)
    .put("scrollMaxCssY", scrollMaxCssY ?: JSONObject.NULL)
    .put("canScrollUp", canScrollUp).put("canScrollDown", canScrollDown)

internal class ReaderChapterBenchmarkController {
    internal data class Render(
        val modeIndex: Int, val payload: EpubParser.WebChapterPayload, val initialPage: Int = 0,
        val prev: EpubParser.WebChapterPayload? = null, val next: EpubParser.WebChapterPayload? = null
    )
    private data class Request(
        val trial: ReaderChapterTrial, val source: ReaderBenchmarkPort,
        val receipt: CompletableDeferred<Long> = CompletableDeferred()
    )
    var render by mutableStateOf<Render?>(null)
        private set
    private var port by mutableStateOf<ReaderBenchmarkPort?>(null)
    private var pending: Request? = null
    var pullDirection by mutableIntStateOf(0)
        private set
    var pullProgress by mutableFloatStateOf(0f)
        private set
    private val reports = mutableListOf<JSONObject>()
    private var committedCount = 0
    private var completedModes = 0
    private var fallbackCount = 0
    private var attemptedCount = 0

    internal fun onPresented(modeIndex: Int, incoming: ReaderBenchmarkPort) {
        val target = render ?: return
        if (target.modeIndex == modeIndex && target.payload.chapterIndex == incoming.chapterIndex)
            port = incoming
    }

    internal fun onBoundary(modeIndex: Int, direction: Int): Boolean {
        val request = pending ?: return false
        val target = render ?: return false
        val actualPort = port ?: return false
        if (target.modeIndex != modeIndex || actualPort !== request.source ||
            !chapterBoundaryReceiptMatches(request.trial.from, request.trial.direction, request.source.documentToken,
                target.payload.chapterIndex, direction, actualPort.documentToken)) return false
        // Exactly one accepted request. The benchmark loads after this same callback
        // the reader normally uses to call selectChapter(); no real history is touched.
        return request.receipt.complete(nowNs())
    }

    internal fun onPullProgress(direction: ChapterPullDirection, progress: Float) {
        pullDirection = when (direction) {
            ChapterPullDirection.NEXT -> 1
            ChapterPullDirection.PREV -> -1
            ChapterPullDirection.NONE -> 0
        }
        pullProgress = progress
    }

    private suspend fun awaitPort(index: Int, chapter: Int, previous: ReaderBenchmarkPort? = null): ReaderBenchmarkPort? =
        withTimeoutOrNull(10000) {
            snapshotFlow {
                port?.takeIf { render?.modeIndex == index && it.chapterIndex == chapter &&
                    (previous == null || (it !== previous && it.documentToken != previous.documentToken)) }
            }.filterNotNull().first()
        }

    private suspend fun awaitNeighbor(source: ReaderBenchmarkPort, direction: Int, available: Boolean): JSONObject? =
        withTimeoutOrNull(2500) {
            while (true) {
                val state = source.neighborState(direction)
                if (state != null && state.optBoolean("available") == available) return@withTimeoutOrNull state
                delay(80)
            }
            @Suppress("UNREACHABLE_CODE")
            null
        }

    internal suspend fun run(
        session: ReaderBenchmarkSession, window: Window?, budgetMs: Double?,
        original: EpubParser.WebChapterPayload, load: suspend (Int) -> EpubParser.WebChapterPayload?
    ) {
        val trials = readerChapterTrials(original.chapterIndex, session.chapterCount)
        try {
            for ((modeIndex, mode) in ReaderBenchmarkModes.withIndex()) {
                currentCoroutineContext().ensureActive()
                session.modeIndex = modeIndex
                session.measured = 0
                session.frameSamples = 0
                session.message = "Chapter transitions · ${modeIndex + 1}/7 · ${mode.label} · loading"
                val frames = ReaderBenchmarkFrames(window, budgetMs)
                val attempts = JSONArray()
                val completedLatency = ReaderBenchmarkSamples(overflowThresholdMs = 20000)
                val parserLatency = ReaderBenchmarkSamples(overflowThresholdMs = 20000)
                val requestLatency = ReaderBenchmarkSamples(overflowThresholdMs = 5000)
                val presentationLatency = ReaderBenchmarkSamples(overflowThresholdMs = 20000)
                val memoryBefore = readerBenchmarkMemory()
                val styles = linkedMapOf<String, Int>()
                val backends = linkedMapOf<String, Int>()
                var successful = 0
                var fallbacks = 0
                var status = "RUNNING"
                var reason = "OK"
                var currentAttempt: JSONObject? = null
                var setupMs: Double? = null
                try {
                    if (trials.isEmpty()) {
                        status = "UNSUPPORTED"; reason = "NO_ADJACENT_CHAPTER"
                        continue
                    }
                    val setup = nowNs()
                    port = null
                    render = Render(modeIndex, original)
                    var source = awaitPort(modeIndex, original.chapterIndex)
                    setupMs = elapsedMs(setup)
                    if (source == null) {
                        status = "FAILED"; reason = "SOURCE_NOT_PRESENTED"
                        continue
                    }
                    frames.register()
                    frames.baselineStart()
                    delay(650)
                    frames.baselineEnd()
                    for ((i, trial) in trials.withIndex()) {
                        currentCoroutineContext().ensureActive()
                        session.message = "Chapter transitions · ${modeIndex + 1}/7 · ${mode.label} · ${if (trial.prepared) "prepared" else "fresh"} ${if (trial.direction > 0) "next" else "previous"}"
                        session.measured = i
                        val sourcePort = source
                        if (sourcePort == null) { status = "FAILED"; reason = "SOURCE_PORT_LOST"; break }
                        val entry = JSONObject()
                            .put("fromChapter", trial.from).put("toChapter", trial.to)
                            .put("direction", trial.direction)
                            .put("condition", if (trial.prepared) "PREPARED_PAYLOAD" else "FRESH_PAYLOAD_PARSE")
                            .put("dispatchKind", if (mode.style == null) "SYNTHETIC_NATIVE_EDGE_PULL" else "PROGRAMMATIC_BOUNDARY_FLIP")
                            .put("selectedStyle", mode.style?.name ?: JSONObject.NULL)
                            .put("expectedSourceEdge", if (trial.direction > 0) "END" else "START")
                            .put("expectedDestinationEdge", if (trial.direction > 0) "START" else "END")
                            .put("sourceToken", sourcePort.documentToken)
                            .put("status", "RUNNING")
                        currentAttempt = entry
                        attempts.put(entry)
                        attemptedCount++
                        fun fail(code: String, unsupported: Boolean = false, timeout: Boolean = false) {
                            status = if (unsupported) "UNSUPPORTED" else "FAILED"
                            reason = code
                            entry.put("status", if (timeout) "TIMEOUT" else status).put("reason", code)
                        }
                        if (sourcePort.chapterIndex != trial.from) {
                            fail("SOURCE_CHAPTER_MISMATCH"); currentAttempt = null; break
                        }
                        val position = sourcePort.position()
                        if (position == null) {
                            fail("SOURCE_STATE_UNAVAILABLE"); currentAttempt = null; break
                        }
                        if (!position.writingMode.startsWith("horizontal") || (mode.style != null && position.direction == "rtl")) {
                            fail("UNSUPPORTED_SOURCE_WRITING_AXIS", unsupported = true)
                            currentAttempt = null; break
                        }
                        // Warm means only this isolated neighbor payload is parsed before
                        // dispatch, not a claim that OS/browser disk caches were cold.
                        var prepared: EpubParser.WebChapterPayload? = null
                        if (trial.prepared) {
                            val preload = nowNs()
                            prepared = withTimeoutOrNull(8000) { load(trial.to) }
                            entry.put("neighborPreparationMs", elapsedMs(preload))
                            if (prepared == null || prepared.chapterIndex != trial.to) {
                                fail("NEIGHBOR_PRELOAD_FAILED"); currentAttempt = null; break
                            }
                        }
                        val r = render!!
                        render = r.copy(
                            prev = prepared?.takeIf { trial.direction < 0 },
                            next = prepared?.takeIf { trial.direction > 0 }
                        )
                        if (mode.style != null) {
                            val neighbor = awaitNeighbor(sourcePort, trial.direction, trial.prepared)
                            if (neighbor == null) {
                                fail("NEIGHBOR_STATE_NOT_CONFIRMED"); currentAttempt = null; break
                            }
                            entry.put("neighborPreviewState", neighbor)
                        }
                        val positionStart = nowNs()
                        val atEdge = sourcePort.prepareBoundary(trial.direction)
                        entry.put("sourceEdgeSetupMs", elapsedMs(positionStart))
                        if (atEdge == null) {
                            fail("SOURCE_EDGE_NOT_VISUALLY_READY"); currentAttempt = null; break
                        }
                        entry.put("sourcePosition", atEdge.json())
                        val request = Request(trial, sourcePort)
                        pending = request
                        val start = nowNs()
                        frames.actionStart()
                        try {
                            val dispatch = sourcePort.requestBoundary(trial.direction, mode.style, atEdge)
                            entry.put("boundaryDispatchAccepted", dispatch.accepted)
                                .put("effectiveStyle", dispatch.effectiveStyle ?: JSONObject.NULL)
                                .put("backend", dispatch.backend ?: JSONObject.NULL)
                                .put("fallbackReason", dispatch.fallbackReason ?: JSONObject.NULL)
                                .put("sourceCommitMs", dispatch.sourceCommitMs ?: JSONObject.NULL)
                                .put("holdSequence", dispatch.holdSequence ?: JSONObject.NULL)
                                .put("jsTurnPreparationMs", dispatch.clonePreparationMs ?: JSONObject.NULL)
                            if (!dispatch.accepted) {
                                fail(dispatch.reason ?: "BOUNDARY_DISPATCH_FAILED",
                                    unsupported = dispatch.outcome == "unsupported", timeout = dispatch.outcome == "timeout")
                                break
                            }
                            val received = withTimeoutOrNull(1000) { request.receipt.await() }
                            if (received == null) {
                                fail("NATIVE_BOUNDARY_ROUTE_NOT_ACCEPTED", timeout = true); break
                            }
                            entry.put("boundaryRouteAccepted", true).put("boundaryRequestMs", elapsedMs(start, received))
                            val parseStart = nowNs()
                            val destination = prepared ?: withTimeoutOrNull(8000) { load(trial.to) }
                            val parseEnd = nowNs()
                            entry.put("payloadLoadMs", elapsedMs(parseStart, parseEnd))
                            if (destination == null || destination.chapterIndex != trial.to) {
                                fail("DESTINATION_PAYLOAD_UNAVAILABLE"); break
                            }
                            // This is a new real chapter load in the SAME production
                            // ReaderChapterSurface. Retain the old document until the
                            // destination's own token-qualified presentation gate.
                            port = null
                            render = Render(modeIndex, destination, initialPage = if (trial.direction > 0) 0 else -1)
                            val destinationPort = awaitPort(modeIndex, trial.to, sourcePort)
                            if (destinationPort == null) {
                                fail("DESTINATION_NOT_PRESENTED", timeout = true); break
                            }
                            val presentation = destinationPort.presentation
                            entry.put("destinationToken", destinationPort.documentToken)
                                .put("destinationPresented", true)
                                .put("destinationPresentationMs", presentation?.let { elapsedMs(parseEnd, it.presentedAtElapsedNanos) } ?: JSONObject.NULL)
                                .put("previousTokenAtSwap", presentation?.previousToken ?: JSONObject.NULL)
                                .put("oldViewRetainedAtSwap", presentation?.previousViewRetainedAtSwap ?: JSONObject.NULL)
                                .put("flashObservation", "NOT_OBSERVED_BY_BENCHMARK")
                            val destPos = destinationPort.position()
                            if (destPos == null) {
                                fail("DESTINATION_POSITION_UNKNOWN"); break
                            }
                            entry.put("destinationPosition", destPos.json())
                            if (!destPos.writingMode.startsWith("horizontal") || (mode.style != null && destPos.direction == "rtl")) {
                                fail("UNSUPPORTED_DESTINATION_WRITING_AXIS", unsupported = true); break
                            }
                            val destinationEdge = destinationPort.confirmDestination(trial.direction)
                            if (destinationEdge == null) {
                                fail("DESTINATION_EDGE_NOT_CONFIRMED"); break
                            }
                            val finish = nowNs()
                            entry.put("destinationPosition", destinationEdge.json()).put("destinationEdgeVerified", true)
                                .put("actionCompletionMs", elapsedMs(start, finish))
                                .put("status", "COMMITTED")
                            val styleMatched = mode.style == null || dispatch.effectiveStyle == mode.style.name
                            entry.put("styleMatched", styleMatched)
                            dispatch.effectiveStyle?.let { styles[it] = (styles[it] ?: 0) + 1 }
                            dispatch.backend?.let { backends[it] = (backends[it] ?: 0) + 1 }
                            successful++; committedCount++
                            if (!styleMatched) { fallbacks++; fallbackCount++ }
                            completedLatency.add(elapsedMs(start, finish))
                            parserLatency.add(elapsedMs(parseStart, parseEnd))
                            requestLatency.add(elapsedMs(start, received))
                            presentation?.let { presentationLatency.add(elapsedMs(parseEnd, it.presentedAtElapsedNanos)) }
                            source = destinationPort
                        } finally {
                            pending = null
                            frames.actionEnd()
                        }
                        currentAttempt = null
                        if (status != "RUNNING") break
                        session.measured = i + 1
                        session.frameSamples = frames.json().getJSONObject("totalAllFrames").optLong("samples")
                    }
                    if (successful == trials.size) {
                        status = "COMPLETED"; reason = if (fallbacks == 0) "OK" else "NAVIGATION_VERIFIED_WITH_STYLE_FALLBACK"; completedModes++
                    } else if (status == "RUNNING") { status = "FAILED"; reason = "INCOMPLETE_TRIALS" }
                    delay(120)
                } catch (e: CancellationException) {
                    status = "CANCELLED"; reason = session.cancelReason ?: "LIFECYCLE_CANCELLED"
                    currentAttempt?.takeIf { it.optString("status") == "RUNNING" }
                        ?.put("status", "CANCELLED")?.put("reason", reason)
                    throw e
                } catch (e: Exception) {
                    status = "FAILED"; reason = "CHAPTER_BENCHMARK_EXCEPTION: ${e.javaClass.simpleName}"
                    currentAttempt?.takeIf { it.optString("status") == "RUNNING" }
                        ?.put("status", "FAILED")?.put("reason", reason)
                } finally {
                    pending = null
                    pullDirection = 0; pullProgress = 0f
                    frames.close()
                    reports.add(JSONObject().put("modeId", mode.id).put("label", mode.label)
                        .put("status", status).put("statusReason", reason)
                        .put("actionKind", "CHAPTER_BOUNDARY_TRANSITION")
                        .put("selectedStyle", mode.style?.name ?: JSONObject.NULL)
                        .put("requestedTransitions", 4).put("attemptedTransitions", attempts.length())
                        .put("committedTransitions", successful).put("fallbackTransitions", fallbacks)
                        .put("styleMatchedAllMeasured", successful == 4 && fallbacks == 0)
                        .put("effectiveStylesObserved", JSONObject(styles as Map<*, *>))
                        .put("effectiveBackendsObserved", JSONObject(backends as Map<*, *>))
                        .put("initialLoadMs", setupMs ?: JSONObject.NULL)
                        .put("baselineIdleFrames", frames.baselineJson()).put("frameMetrics", frames.json())
                        .put("latenciesMs", JSONObject().put("actionCompletion", completedLatency.json())
                            .put("requestReceipt", requestLatency.json()).put("payloadLoad", parserLatency.json())
                            .put("destinationPresentation", presentationLatency.json()))
                        .put("memoryBefore", memoryBefore).put("memoryAfter", readerBenchmarkMemory())
                        .put("trials", attempts))
                }
            }
        } finally {
            pending = null
            render = null
            port = null
        }
    }

    internal fun report(): JSONObject {
        val modes = JSONArray()
        ReaderBenchmarkModes.forEach { mode ->
            modes.put(reports.firstOrNull { it.optString("modeId") == mode.id }
                ?: JSONObject().put("modeId", mode.id).put("label", mode.label).put("status", "NOT_RUN"))
        }
        return JSONObject()
            .put("schemaVersion", 1).put("modesTotal", 7).put("modesCompleted", completedModes)
            .put("trialsRequested", 28).put("trialsAttempted", attemptedCount)
            .put("trialsCommitted", committedCount).put("fallbackTransitions", fallbackCount)
            .put("isPartial", committedCount != 28)
            .put("note", "Completed means actual destination edge verified; style fallbacks remain counted separately and are not animation passes. Fresh payload parse vs prepared isolated neighbor; OS/WebView cache not cleared. Source edge positioning and prepared neighbor loading excluded from action time. Flow synthetic pull traverses actual native gesture handler, Paged uses production boundary flip. Actual destination token/edge verified; View retention evidence is not proof of no visible flashes.")
            .put("modes", modes)
    }
}

@Composable
internal fun ReaderChapterBenchmarkSurface(
    controller: ReaderChapterBenchmarkController, session: ReaderBenchmarkSession,
    fileKey: String, isDirectPath: Boolean, allHighlights: List<BookmarkEntity>, backgroundColor: Color
) {
    val render = controller.render ?: return
    val mode = ReaderBenchmarkModes[render.modeIndex]
    val settings = session.settings.copy(readingMode = mode.mode,
        pageTurnStyle = mode.style ?: session.settings.pageTurnStyle, pageTurnSound = false).forReaderDocument()
    val index = render.modeIndex
    val chapter = render.payload.chapterIndex
    val highlights = allHighlights.filter { it.chapterIndex == chapter && it.type == "HIGHLIGHT" }
    val accept: (ReaderBenchmarkPort) -> Unit = { controller.onPresented(index, it) }
    val prev = chapter > 0
    val next = chapter < session.chapterCount - 1
    // Keep the same keyed renderer for all four trials within a mode. Changing
    // payload invokes its actual double-buffered chapter transition, not remount.
    Box(Modifier.fillMaxSize().background(backgroundColor)) {
        if (mode.style != null) PagedReader(
            fileKey = fileKey, isDirectPath = isDirectPath, chapterPayload = render.payload,
            prevChapterPayload = render.prev, nextChapterPayload = render.next,
            readerSettings = settings, activeSentenceIndex = -1, hasPrevChapter = prev, hasNextChapter = next,
            chapterHighlights = highlights, initialPageOnLoad = render.initialPage,
            onPrevChapterRequested = { controller.onBoundary(index, -1) },
            onNextChapterRequested = { controller.onBoundary(index, 1) },
            modifier = Modifier.fillMaxSize(), onBenchmarkPort = accept
        ) else {
            val offset by animateFloatAsState(
                targetValue = chapterPullOffsetDp(controller.pullDirection, controller.pullProgress),
                animationSpec = tween(if (controller.pullDirection == 0) 180 else 36), label = "benchmarkChapterPull"
            )
            EpubWebView(
                fileKey = fileKey, isDirectPath = isDirectPath, chapterPayload = render.payload,
                readerSettings = settings, activeSentenceIndex = -1, hasPrevChapter = prev, hasNextChapter = next,
                chapterHighlights = highlights, initialPageOnLoad = render.initialPage,
                onPullPrevChapter = { controller.onBoundary(index, -1) },
                onPullNextChapter = { controller.onBoundary(index, 1) },
                onPullProgress = controller::onPullProgress,
                modifier = Modifier.fillMaxSize().graphicsLayer { translationY = offset.dp.toPx() },
                onBenchmarkPort = accept
            )
            ReaderPullRing(paperOffsetDp = offset, committing = false,
                hasTarget = if (offset <= 0f) next else prev, accent = MaterialTheme.colorScheme.primary)
        }
    }
}
