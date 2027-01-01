package com.example.ui.components

import android.content.Intent
import android.os.Build
import android.os.SystemClock
import android.view.Window
import android.webkit.WebView
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.example.BuildConfig
import com.example.data.db.BookmarkEntity
import com.example.data.prefs.PageTurnStyle
import com.example.data.prefs.ReaderMode
import com.example.data.prefs.ReaderSettings
import com.example.data.prefs.forReaderDocument
import com.example.epub.EpubParser
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import org.json.JSONArray
import org.json.JSONObject

internal data class ReaderBenchmarkMode(val id: String, val label: String, val style: PageTurnStyle?) {
    val mode: ReaderMode get() = if (style == null) ReaderMode.SCROLL else ReaderMode.PAGED
}
internal val ReaderBenchmarkModes = listOf(
    ReaderBenchmarkMode("FLOW", "Continuous Flow", null),
    ReaderBenchmarkMode("PAGED_INSTANT", "Paged · Instant", PageTurnStyle.NONE),
    ReaderBenchmarkMode("PAGED_CURL", "Paged · Paper Curl", PageTurnStyle.CURL_SHADOW),
    ReaderBenchmarkMode("PAGED_COVER", "Paged · Cover", PageTurnStyle.COVER),
    ReaderBenchmarkMode("PAGED_FADE", "Paged · Fade", PageTurnStyle.FADE),
    ReaderBenchmarkMode("PAGED_SHIFT", "Paged · Shift", PageTurnStyle.SHIFT),
    ReaderBenchmarkMode("PAGED_SLIDE", "Paged · Slide", PageTurnStyle.SLIDE)
)

/**
 * User settings and actual reading surface remain untouched. Each test mounts a
 * disposable, real production renderer for the same chapter at the same viewport.
 * Benchmark callbacks never write reading history. The original surface is kept
 * attached below it, so no lossy page-ratio round trip is needed after the run.
 */
internal class ReaderBenchmarkSession(
    val settings: ReaderSettings,
    val chapterIndex: Int,
    val chapterCount: Int,
    val originalPage: Int,
    val originalRatio: Float,
    val originalScrollY: Int,
    val originalVisibleSentence: Int,
    val originalChrome: Boolean,
    val originalAutoScroll: Boolean,
    val originalFollow: Boolean,
    val viewport: IntSize
) {
    var modeIndex by mutableIntStateOf(-1)
        internal set
    var chapterTrack by mutableStateOf(false)
        internal set
    var message by mutableStateOf("Preparing benchmark…")
        internal set
    var measured by mutableIntStateOf(0)
        internal set
    var frameSamples by mutableLongStateOf(0)
        internal set
    private var job: Job? = null
    var cancelReason: String? = null
        private set
    internal fun attach(job: Job?) {
        this.job = job
        cancelReason?.let { job?.cancel(CancellationException(it)) }
    }
    fun cancel(reason: String = "USER_CANCELLED") {
        if (cancelReason == null) cancelReason = reason
        job?.cancel(CancellationException(reason))
    }
}

private class ModeReport(val mode: ReaderBenchmarkMode, val frames: ReaderBenchmarkFrames) {
    var setupMs: Long? = null
    var warmups = 0
    var attempted = 0
    var status = "NOT_RUN"
    var reason = "NOT_ATTEMPTED"
    val outcomes = linkedMapOf("committed" to 0, "unsupported" to 0, "error" to 0, "timeout" to 0, "cancelled" to 0)
    val styles = linkedMapOf<String, Int>()
    val backends = linkedMapOf<String, Int>()
    val rejections = linkedMapOf<String, Int>()
    val visited = mutableSetOf<Int>()
    var forward = 0
    var backward = 0
    val completion = ReaderBenchmarkSamples(overflowThresholdMs = 5000)
    val commit = ReaderBenchmarkSamples(overflowThresholdMs = 5000)
    val fallbackCompletion = ReaderBenchmarkSamples(overflowThresholdMs = 5000)
    var fallbackPositionCommits = 0
    val ready = ReaderBenchmarkSamples(overflowThresholdMs = 5000)
    val clonePreparation = ReaderBenchmarkSamples(overflowThresholdMs = 5000)
    val memoryBefore = readerBenchmarkMemory()
    var memoryAfter: JSONObject? = null
    var actionInFlight = false
    var lastReason: String? = null
    var consecutiveFailures = 0
    fun record(result: ReaderBenchmarkPort.Action, direction: Int) {
        outcomes[result.outcome] = (outcomes[result.outcome] ?: 0) + 1
        if (direction > 0) forward++ else backward++
        result.from?.let(visited::add)
        result.to?.let(visited::add)
        result.effectiveStyle?.let { styles[it] = (styles[it] ?: 0) + 1 }
        result.backend?.let { backends[it] = (backends[it] ?: 0) + 1 }
        if (result.outcome == "committed") {
            result.completionMs?.let { completion.add(it) }
            result.commitMs?.let { commit.add(it) }
            result.readyMs?.let { ready.add(it) }
            result.clonePreparationMs?.let { clonePreparation.add(it) }
            consecutiveFailures = 0
            lastReason = null
        } else {
            if (result.outcome == "unsupported" && result.to != null && result.from != result.to) {
                fallbackPositionCommits++
                result.completionMs?.let { fallbackCompletion.add(it) }
            }
            val why = result.reason ?: result.outcome
            rejections[why] = (rejections[why] ?: 0) + 1
            consecutiveFailures = if (why == lastReason) consecutiveFailures + 1 else 1
            lastReason = why
        }
    }
    fun json(): JSONObject = JSONObject()
        .put("modeId", mode.id).put("label", mode.label).put("readerMode", mode.mode.name)
        .put("actionKind", if (mode.style == null) "SCROLL_STEP" else "PAGED_TURN")
        .put("dispatchKind", "PROGRAMMATIC_TRIGGER")
        .put("status", status).put("statusReason", reason)
        .put("stoppedEarly", attempted < 25).put("selectedStyle", mode.style?.name ?: JSONObject.NULL)
        .put("effectiveStylesObserved", JSONObject(styles as Map<*, *>))
        .put("effectiveBackendsObserved", JSONObject(backends as Map<*, *>))
        .put("styleMatchedAllMeasured", attempted == 25 && outcomes["committed"] == 25 &&
            (mode.style == null || styles[mode.style.name] == 25))
        .put("warmupActionsExcluded", warmups).put("measuredActionsRequested", 25)
        .put("measuredActionsAttempted", attempted)
        .put("outcomes", JSONObject(outcomes as Map<*, *>))
        .put("rejectionReasons", JSONObject(rejections as Map<*, *>))
        .put("fallbackPositionCommits", fallbackPositionCommits)
        .put("directions", JSONObject().put("forward", forward).put("backward", backward).put("uniquePositionsVisited", visited.size))
        .put("initialLoadAndSettleMs", setupMs ?: JSONObject.NULL)
        .put("baselineIdleFrames", frames.baselineJson()).put("frameMetrics", frames.json())
        .put("latenciesMs", JSONObject().put("actionCompletion", completion.json()).put("commitReceipt", commit.json())
            .put("readyAfterCommit", ready.json()).put("fallbackCompletion", fallbackCompletion.json())
            .put("jsTurnPreparation", clonePreparation.json())
            .put("capture", JSONObject.NULL).put("captureUnavailableReason", "No native bitmap capture in this renderer"))
        .put("memoryBefore", memoryBefore).put("memoryAfter", memoryAfter ?: JSONObject.NULL)
}

private fun environment(window: Window?, session: ReaderBenchmarkSession): JSONObject {
    val hz = runCatching {
        @Suppress("DEPRECATION")
        window?.windowManager?.defaultDisplay?.refreshRate?.toDouble()
    }.getOrNull()?.takeIf { it.isFinite() && it > 0 }
    val wv = runCatching { WebView.getCurrentWebViewPackage() }.getOrNull()
    val settings = session.settings
    return JSONObject().put("appVersion", BuildConfig.VERSION_NAME).put("appVersionCode", BuildConfig.VERSION_CODE)
        .put("androidApi", Build.VERSION.SDK_INT).put("deviceModel", "${Build.MANUFACTURER} ${Build.MODEL}")
        .put("webViewPackage", wv?.let { "${it.packageName} ${it.versionName}" } ?: JSONObject.NULL)
        .put("viewportWidthPx", session.viewport.width).put("viewportHeightPx", session.viewport.height)
        .put("refreshRateHz", hz ?: JSONObject.NULL).put("refreshRateMeasured", hz != null)
        .put("jankBudgetMs", hz?.let { 1000.0 / it } ?: JSONObject.NULL)
        .put("fontSizeSp", settings.fontSizeSp).put("lineSpacing", settings.lineSpacing)
        .put("horizontalMarginDp", settings.horizontalMarginDp)
        .put("condensePercent", settings.typography.layout.condense)
        .put("effectiveCondensePercent", if (settings.usePublisherStyling && !settings.typography.effectiveOverride(com.example.data.prefs.TypographyOverrideField.CONDENSE)) 100 else settings.typography.layout.condense)
        .put("pageTurnSpeedMs", settings.pageTurnSpeedMs).put("themeMode", settings.themeMode.name)
        .put("chapterLabel", "chapter_index_${session.chapterIndex}")
        .put("chapterIndex", session.chapterIndex).put("chapterCount", session.chapterCount)
        .put("candidate", "JS page-clone renderer")
        .put("originalSurfaceRetained", true)
}

/** The benchmark body occupies exactly the reader's existing content viewport. */
@Composable
internal fun ReaderBenchmarkSurface(
    session: ReaderBenchmarkSession,
    window: Window?,
    fileKey: String,
    isDirectPath: Boolean,
    chapterPayload: EpubParser.WebChapterPayload,
    chapterHighlights: List<BookmarkEntity>,
    allChapterHighlights: List<BookmarkEntity>,
    loadBenchmarkChapter: suspend (Int) -> EpubParser.WebChapterPayload?,
    backgroundColor: Color,
    beforeRun: suspend () -> Unit,
    onFinished: (JSONObject) -> Unit,
    modifier: Modifier = Modifier
) {
    var readyPort by remember(session) { mutableStateOf<Pair<Int, ReaderBenchmarkPort>?>(null) }
    val latestFinished by rememberUpdatedState(onFinished)
    val latestBeforeRun by rememberUpdatedState(beforeRun)
    val latestLoadBenchmarkChapter by rememberUpdatedState(loadBenchmarkChapter)
    val chapterController = remember(session) { ReaderChapterBenchmarkController() }
    Box(modifier.background(backgroundColor)) {
        val index = session.modeIndex
        if (session.chapterTrack && index in ReaderBenchmarkModes.indices) key("chapter-transitions", index) {
            ReaderChapterBenchmarkSurface(chapterController, session, fileKey, isDirectPath,
                allChapterHighlights, backgroundColor)
        } else if (index in ReaderBenchmarkModes.indices) key(index) {
            val mode = ReaderBenchmarkModes[index]
            val settings = session.settings.copy(readingMode = mode.mode,
                pageTurnStyle = mode.style ?: session.settings.pageTurnStyle, pageTurnSound = false).forReaderDocument()
            val accept: (ReaderBenchmarkPort) -> Unit = { port ->
                if (session.modeIndex == index) readyPort = index to port
            }
            if (mode.style != null) PagedReader(
                fileKey = fileKey, isDirectPath = isDirectPath, chapterPayload = chapterPayload,
                readerSettings = settings, activeSentenceIndex = -1,
                hasPrevChapter = false, hasNextChapter = false, chapterHighlights = chapterHighlights,
                onPrevChapterRequested = { false }, onNextChapterRequested = { false },
                modifier = Modifier.fillMaxSize(), onBenchmarkPort = accept
            ) else EpubWebView(
                fileKey = fileKey, isDirectPath = isDirectPath, chapterPayload = chapterPayload,
                readerSettings = settings, activeSentenceIndex = -1,
                hasPrevChapter = false, hasNextChapter = false, chapterHighlights = chapterHighlights,
                onPullPrevChapter = {}, onPullNextChapter = {},
                modifier = Modifier.fillMaxSize(), onBenchmarkPort = accept
            )
        }
    }
    LaunchedEffect(session) {
        val startedWall = System.currentTimeMillis()
        val started = SystemClock.elapsedRealtime()
        val env = environment(window, session)
        val budget = env.optDouble("jankBudgetMs", Double.NaN).takeIf { it.isFinite() }
        val reports = mutableListOf<ModeReport>()
        var active: ModeReport? = null
        var fatal: String? = null
        var cancelled = false
        session.attach(coroutineContext[Job])
        try {
            latestBeforeRun()
            for ((index, mode) in ReaderBenchmarkModes.withIndex()) {
                ensureActive()
                val setup = SystemClock.elapsedRealtime()
                val frames = ReaderBenchmarkFrames(window, budget)
                val report = ModeReport(mode, frames)
                active = report
                reports.add(report)
                report.status = "RUNNING"
                session.message = "${index + 1}/7 · ${mode.label} · loading"
                session.measured = 0
                session.frameSamples = 0
                readyPort = null
                session.modeIndex = index
                val port = withTimeoutOrNull(10000) {
                    snapshotFlow { readyPort?.takeIf { it.first == index }?.second }.filterNotNull().first()
                }
                if (port == null) {
                    report.status = "FAILED"; report.reason = "SURFACE_NOT_PRESENTED"
                    report.memoryAfter = readerBenchmarkMemory()
                    active = null
                    continue
                }
                // Wait for the newly presented surface's fonts/images/first paint, separately
                // from measured actions. Its real production readiness gate already succeeded.
                delay(220)
                val position = port.position()
                report.setupMs = SystemClock.elapsedRealtime() - setup
                val unavailable = when {
                    position == null -> "NO_VALID_DOCUMENT_STATE"
                    !position.writingMode.startsWith("horizontal") -> "VERTICAL_OR_SIDEWAYS_ROOT"
                    mode.style != null && position.direction == "rtl" -> "RTL_PAGINATION_NOT_SUPPORTED_BY_CANDIDATE"
                    mode.style != null && position.total < 3 -> "NEED_AT_LEAST_THREE_PAGES"
                    mode.style == null && !position.scrollable -> "NO_SCROLL_DISTANCE"
                    else -> null
                }
                if (unavailable != null) {
                    report.status = "UNSUPPORTED"; report.reason = unavailable
                    report.memoryAfter = readerBenchmarkMemory()
                    active = null
                    continue
                }
                val planner = ReaderBenchmarkDirectionPlanner()
                suspend fun nextDirection(): Int? {
                    return if (mode.style == null) planner.next(port.canScroll(1), port.canScroll(-1))
                    else port.position()?.let { planner.next((it.page + 1 < it.total), (it.page > 0)) }
                }
                frames.register()
                try {
                    frames.baselineStart()
                    delay(650)
                    frames.baselineEnd()
                    var warmupFailure: String? = null
                    repeat(2) {
                        if (warmupFailure != null) return@repeat
                        session.message = "${index + 1}/7 · ${mode.label} · warmup ${it + 1}/2"
                        val direction = nextDirection()
                        if (direction == null) warmupFailure = "NO_VALID_WARMUP_DIRECTION"
                        else {
                            val result = port.turn(direction, mode.style)
                            report.warmups++
                            // A cold illustration may fall back once while decoding. A
                            // real move is still a useful warmup, never a measured PASS.
                            if (result.outcome != "committed" && !(result.outcome == "unsupported" && result.to != null))
                                warmupFailure = result.reason ?: result.outcome
                        }
                    }
                    if (warmupFailure != null) {
                        report.status = "FAILED"; report.reason = "WARMUP: $warmupFailure"
                        continue
                    }
                    var lastUpdate = 0L
                    for (i in 0 until 25) {
                        ensureActive()
                        val direction = nextDirection()
                        if (direction == null) {
                            report.reason = "NO_VALID_DIRECTION"
                            break
                        }
                        val now = SystemClock.elapsedRealtime()
                        if (i == 0 || now - lastUpdate >= 1000) {
                            session.message = "${index + 1}/7 · ${mode.label} · action ${i + 1}/25"
                            session.measured = i
                            session.frameSamples = report.frames.json().getJSONObject("totalAllFrames").optLong("samples")
                            lastUpdate = now
                        }
                        report.attempted++
                        report.actionInFlight = true
                        frames.actionStart()
                        val result = try { port.turn(direction, mode.style) } finally { frames.actionEnd() }
                        report.actionInFlight = false
                        report.record(result, direction)
                        // Stop immediately on a timeout or lost document; never spend 25
                        // identical 3.5 s waits. Repeated explicit fallback may vary by page.
                        if (result.outcome == "timeout" || result.outcome == "error" || report.consecutiveFailures >= 2) {
                            report.reason = result.reason ?: result.outcome
                            break
                        }
                    }
                    session.measured = report.attempted
                    if (report.attempted == 25 && report.outcomes["committed"] == 25 && report.visited.size >= 3) {
                        report.status = "COMPLETED"; report.reason = "OK"
                    } else if ((report.outcomes["error"] ?: 0) > 0 || (report.outcomes["timeout"] ?: 0) > 0) {
                        report.status = "FAILED"
                    } else {
                        report.status = "UNSUPPORTED"
                        if (report.reason == "NOT_ATTEMPTED") report.reason = report.lastReason ?: "INSUFFICIENT_DISTINCT_POSITIONS"
                    }
                    delay(120) // collect already timestamped frames still queued for delivery
                } finally {
                    frames.close()
                    report.memoryAfter = readerBenchmarkMemory()
                }
                active = null
            }
            // Same all-in-one button, separate track. No change to the existing
            // within-chapter actions, data or latency semantics.
            session.chapterTrack = true
            session.modeIndex = -1
            session.message = "Preparing chapter transitions…"
            chapterController.run(session, window, budget, chapterPayload) { latestLoadBenchmarkChapter(it) }
        } catch (e: CancellationException) {
            cancelled = true
            fatal = session.cancelReason ?: "LIFECYCLE_CANCELLED"
        } catch (e: Exception) {
            fatal = "BENCHMARK_EXCEPTION: ${e.javaClass.simpleName}"
        } finally {
            active?.let {
                if (it.actionInFlight) it.outcomes["cancelled"] = it.outcomes.getValue("cancelled") + 1
                if (it.status == "RUNNING") {
                    it.status = if (cancelled) "CANCELLED" else "FAILED"
                    it.reason = fatal ?: "ABORTED"
                }
                it.frames.close()
                it.memoryAfter = readerBenchmarkMemory()
            }
            session.attach(null)
            session.modeIndex = -1
            val finished = System.currentTimeMillis()
            val jsonReports = JSONArray()
            ReaderBenchmarkModes.forEach { mode ->
                val report = reports.firstOrNull { it.mode == mode }
                jsonReports.put(report?.json() ?: JSONObject()
                    .put("modeId", mode.id).put("label", mode.label).put("status", "NOT_RUN"))
            }
            val completed = reports.count { it.status == "COMPLETED" }
            val chapterReport = chapterController.report()
            latestFinished(JSONObject()
                .put("schemaVersion", 2).put("source", "Android Window.FrameMetrics")
                .put("note", "Window UI frame metrics only, not WebView compositor FPS. Programmatic dispatch is not touch-to-glass latency. Flow uses the production smooth-scroll step, with a 150ms stable-position confirmation; actionCompletion includes visual readiness. Original surface retained beneath benchmark, INVISIBLE; frame and memory costs are for the Activity Window/process, not a standalone renderer.")
                .put("startedAtEpochMs", startedWall).put("finishedAtEpochMs", finished)
                .put("durationMs", SystemClock.elapsedRealtime() - started)
                .put("cancelled", cancelled).put("isPartial", cancelled || fatal != null || completed != 7 || chapterReport.optBoolean("isPartial"))
                .put("cancelReason", fatal ?: JSONObject.NULL).put("modesCompleted", completed)
                .put("modesTotal", 7).put("environment", env).put("modes", jsonReports)
                .put("chapterTransitions", chapterReport))
        }
    }
}

@Composable
internal fun ReaderBenchmarkProgress(session: ReaderBenchmarkSession, modifier: Modifier = Modifier) {
    Surface(modifier = modifier.testTag("reader_benchmark_progress"), tonalElevation = 6.dp,
        shape = MaterialTheme.shapes.medium) {
        Column(Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Text(session.message, style = MaterialTheme.typography.labelMedium)
            Text("${session.measured}/${if (session.chapterTrack) 4 else 25} actions · ${session.frameSamples} UI frame samples",
                style = MaterialTheme.typography.labelSmall)
            LinearProgressIndicator(progress = {
                (if (session.chapterTrack) (175 + session.modeIndex.coerceAtLeast(0) * 4 + session.measured) / 203f
                else (session.modeIndex.coerceAtLeast(0) * 25 + session.measured) / 203f).coerceIn(0f, 1f)
            }, modifier = Modifier.fillMaxWidth())
            TextButton(onClick = { session.cancel() }, modifier = Modifier.testTag("reader_benchmark_cancel")) { Text("Cancel") }
        }
    }
}

@Composable
internal fun ReaderBenchmarkReportDialog(report: String, onDismiss: () -> Unit) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val summary = remember(report) {
        val json = JSONObject(report)
        val chapters = json.optJSONObject("chapterTransitions")
        "${json.optInt("modesCompleted")}/7 within-chapter modes completed · " +
            "${chapters?.optInt("trialsCommitted") ?: 0}/28 chapter transitions · " +
            "${chapters?.optInt("fallbackTransitions") ?: 0} chapter style fallbacks · " +
            "${json.optLong("durationMs") / 1000}s" +
            if (json.optBoolean("isPartial")) " · partial/failed modes included" else ""
    }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) scope.launch {
            val wrote = withContext(Dispatchers.IO) {
                runCatching { context.contentResolver.openOutputStream(uri, "wt")?.use {
                    it.write(report.toByteArray(Charsets.UTF_8)); true
                } ?: false }.getOrDefault(false)
            }
            Toast.makeText(context, if (wrote) "Benchmark saved" else "Could not save benchmark", Toast.LENGTH_SHORT).show()
        }
    }
    AlertDialog(onDismissRequest = onDismiss,
        title = { Text("Reader benchmark") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(summary)
                Text("Programmatic navigation and Window UI frame metrics, not touch latency or WebView compositor FPS.")
                OutlinedButton(onClick = { clipboard.setText(AnnotatedString(report)) }, modifier = Modifier.fillMaxWidth()
                    .testTag("reader_benchmark_copy")) { Text("Copy combined JSON") }
                OutlinedButton(onClick = { save.launch("lexivoice-benchmark-v2.json") }, modifier = Modifier.fillMaxWidth()
                    .testTag("reader_benchmark_save")) { Text("Save JSON") }
                OutlinedButton(onClick = {
                    val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
                    runCatching { context.startActivity(Intent.createChooser(send, "Share benchmark JSON")) }
                }, modifier = Modifier.fillMaxWidth()) { Text("Share JSON") }
            }
        }, confirmButton = { TextButton(onClick = onDismiss) { Text("Done") } })
}
