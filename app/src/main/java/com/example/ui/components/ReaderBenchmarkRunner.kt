package com.example.ui.components

import android.app.Activity
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.FrameMetrics
import android.view.Window
import android.webkit.WebView
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.example.data.prefs.PageTurnStyle
import com.example.data.prefs.ReaderMode
import com.example.data.prefs.ReaderSettings
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import java.util.Locale
import kotlin.math.abs

internal data class BenchmarkRestoreSnapshot(
    val settings: ReaderSettings,
    val chapterIndex: Int,
    val chapterCount: Int,
    val page: Int,
    val ratio: Float,
    val scrollY: Int,
    val showChrome: Boolean,
    val followEnabled: Boolean,
    val autoScrollRequested: Boolean,
    val viewportWidthPx: Int,
    val viewportHeightPx: Int,
    val density: Float,
    val originalLogicalScrollerX: Boolean = false
)

/**
 * Lifecycle-owned sequential 7-mode benchmark coordinator.
 *
 * Uses temporary [overrideSettings] rather than writing to DataStore, suppresses reading-history
 * saves/haptics/sounds while active, pauses on lifecycle exit or user Cancel, and always restores
 * the reader's original mode, position, and ephemeral chrome state in `try/finally`.
 */
internal class ReaderBenchmarkController {
    private val _uiState = MutableStateFlow(BenchmarkUiState())
    val uiState: StateFlow<BenchmarkUiState> = _uiState.asStateFlow()

    var overrideSettings by mutableStateOf<ReaderSettings?>(null)
        private set

    var activeReport by mutableStateOf<BenchmarkReport?>(null)
        private set

    /** Called only after the original chapter's new presentation and reported position match. */
    fun confirmRestoration() {
        val report = activeReport ?: return
        activeReport = report.copy(
            restoreEvidence = report.restoreEvidence.copy(restored = true, failureReason = null),
            isPartial = report.cancelled || report.modes.size < BenchmarkModeSpec.entries.size ||
                report.modes.any { it.status != BenchmarkModeStatus.COMPLETED }
        )
    }

    /** Preserve measurements even when restoring the original viewport fails. */
    fun recordRestoreFailure(reason: String) {
        val report = activeReport ?: return
        activeReport = report.copy(
            restoreEvidence = report.restoreEvidence.copy(restored = false, failureReason = reason),
            isPartial = true
        )
    }

    val isRunning: Boolean
        get() = _uiState.value.running

    private var runJob: Job? = null
    private var frameListenerWindow: Window? = null
    private var frameListener: Window.OnFrameMetricsAvailableListener? = null

    @Volatile
    private var activeStageCollector: BenchmarkStageCollector? = null

    @Volatile
    private var activeBaselineCollector: BenchmarkMetricBucket? = null

    @Volatile
    private var inCapturePhase: Boolean = false

    @Volatile
    private var pendingTurnDeferred: CompletableDeferred<TurnTelemetryRecord>? = null

    @Volatile
    private var pendingScrollDeferred: CompletableDeferred<Float>? = null

    @Volatile
    private var pendingPresentedDeferred: CompletableDeferred<ReaderMode>? = null

    @Volatile
    private var lastObservedPage: Int = 0

    @Volatile
    private var lastObservedTotalPages: Int = 1

    @Volatile
    private var lastObservedRatio: Float = 0f

    @Volatile
    private var lastObservedAxis: ReaderAxisState = ReaderAxisState.forMode(ReaderMode.SCROLL)

    @Volatile
    private var lastUiUpdateMs: Long = 0L

    fun dismissReport() {
        activeReport = null
    }

    fun onDocumentPresented(mode: ReaderMode) {
        pendingPresentedDeferred?.complete(mode)
    }

    fun onAxisStateChanged(axis: ReaderAxisState) {
        lastObservedAxis = axis
    }

    fun onPageStateChanged(page: Int, total: Int) {
        lastObservedPage = page
        lastObservedTotalPages = total.coerceAtLeast(1)
    }

    fun onScrollFractionChanged(ratio: Float) {
        lastObservedRatio = ratio.coerceIn(0f, 1f)
        pendingScrollDeferred?.complete(lastObservedRatio)
    }

    fun onTurnTelemetry(record: TurnTelemetryRecord) {
        pendingTurnDeferred?.complete(record)
    }

    fun setCapturePhase(active: Boolean) {
        inCapturePhase = active
    }

    fun cancel(reason: String = "Cancelled by user") {
        val job = runJob ?: return
        _uiState.value = _uiState.value.copy(phaseLabel = "Cancelling & restoring…")
        pendingTurnDeferred?.cancel(CancellationException(reason))
        pendingScrollDeferred?.cancel(CancellationException(reason))
        pendingPresentedDeferred?.cancel(CancellationException(reason))
        job.cancel(CancellationException(reason))
    }

    fun start(
        scope: CoroutineScope,
        activity: Activity?,
        snapshot: BenchmarkRestoreSnapshot,
        currentAxis: ReaderAxisState,
        currentTotalPages: Int,
        dispatchPageFlip: (Int) -> Unit,
        dispatchScrollFraction: (Float) -> Unit,
        dispatchPagedRatio: (Float) -> Unit,
        dispatchScrollY: (Int) -> Unit,
        setChromeVisible: (Boolean) -> Unit,
        setFollowEnabled: (Boolean) -> Unit,
        setAutoScroll: (Boolean) -> Unit,
        onBeforeRun: () -> Unit,
        awaitViewportSaves: suspend () -> Unit,
        onRestored: (BenchmarkRestoreSnapshot) -> Unit
    ) {
        if (isRunning) return
        activeReport = null
        lastObservedAxis = currentAxis
        lastObservedPage = snapshot.page
        lastObservedTotalPages = currentTotalPages.coerceAtLeast(1)
        lastObservedRatio = snapshot.ratio

        val startedAtEpochMs = System.currentTimeMillis()
        val window = activity?.window
        val (refreshHz, refreshMeasured) = resolveDisplayRefreshHz(window)
        val jankBudgetMs = computeJankBudgetMs(refreshHz)
        val (appVersion, appVersionCode) = resolveAppVersionInfo(activity)
        val webViewPkg = if (Build.VERSION.SDK_INT >= 26) {
            runCatching { WebView.getCurrentWebViewPackage()?.let { "${it.packageName} ${it.versionName}" } }.getOrNull()
        } else null

        val env = BenchmarkEnvironment(
            appVersion = appVersion,
            appVersionCode = appVersionCode,
            androidApi = Build.VERSION.SDK_INT,
            deviceModel = "${Build.MANUFACTURER} ${Build.MODEL}".trim(),
            webViewPackage = webViewPkg,
            viewportWidthPx = snapshot.viewportWidthPx,
            viewportHeightPx = snapshot.viewportHeightPx,
            density = snapshot.density,
            refreshRateHz = refreshHz,
            refreshRateMeasured = refreshMeasured,
            jankBudgetMs = jankBudgetMs,
            fontSizeSp = snapshot.settings.fontSizeSp,
            lineSpacing = snapshot.settings.lineSpacing,
            horizontalMarginDp = snapshot.settings.horizontalMarginDp,
            condensePercent = snapshot.settings.typography.layout.condense,
            pageTurnSpeedMs = snapshot.settings.pageTurnSpeedMs,
            themeMode = snapshot.settings.themeMode.name,
            chapterLabel = "chapter_index_${snapshot.chapterIndex}",
            chapterIndex = snapshot.chapterIndex,
            chapterCount = snapshot.chapterCount
        )

        onBeforeRun()
        setChromeVisible(false)
        setFollowEnabled(false)
        setAutoScroll(false)

        _uiState.value = BenchmarkUiState(
            running = true,
            modeIndex = 0,
            totalModes = BenchmarkModeSpec.entries.size,
            modeLabel = "Preparing",
            phaseLabel = "Starting benchmark…"
        )

        val collectedModes = mutableListOf<BenchmarkModeReport>()
        var cancelled = false
        var cancelReason: String? = null

        runJob = scope.launch {
            try {
                awaitViewportSaves()
                attachFrameMetricsListener(window)
                for ((idx, spec) in BenchmarkModeSpec.entries.withIndex()) {
                    val modeNumber = idx + 1
                    val modeReport = runSingleMode(
                        spec = spec,
                        modeNumber = modeNumber,
                        totalModes = BenchmarkModeSpec.entries.size,
                        baseSettings = snapshot.settings,
                        jankBudgetMs = jankBudgetMs,
                        dispatchPageFlip = dispatchPageFlip,
                        dispatchScrollFraction = dispatchScrollFraction
                    )
                    collectedModes.add(modeReport)
                }
            } catch (ce: CancellationException) {
                cancelled = true
                cancelReason = ce.message?.takeIf { it.isNotBlank() } ?: "Cancelled"
            } catch (t: Throwable) {
                cancelled = true
                cancelReason = t.message?.takeIf { it.isNotBlank() } ?: t::class.java.simpleName
            } finally {
                detachFrameMetricsListener()
                activeStageCollector = null
                activeBaselineCollector = null
                pendingTurnDeferred = null
                pendingScrollDeferred = null
                pendingPresentedDeferred = null
                inCapturePhase = false

                // Always restore temporary reader state, chrome, and original reading position.
                runCatching {
                    overrideSettings = null
                    setChromeVisible(snapshot.showChrome)
                    setFollowEnabled(snapshot.followEnabled)
                    setAutoScroll(snapshot.autoScrollRequested)
                    onRestored(snapshot)
                }

                val isPartial = true // Remains partial until actual post-restore presentation is observed.
                activeReport = BenchmarkReport(
                    startedAtEpochMs = startedAtEpochMs,
                    finishedAtEpochMs = System.currentTimeMillis(),
                    cancelled = cancelled,
                    isPartial = isPartial,
                    cancelReason = cancelReason,
                    environment = env,
                    restoreEvidence = BenchmarkRestoreEvidence(
                        attempted = true,
                        restored = false,
                        originalMode = snapshot.settings.readingMode.name,
                        originalTurnStyle = snapshot.settings.pageTurnStyle.name,
                        originalChapterIndex = snapshot.chapterIndex,
                        originalPage = snapshot.page,
                        originalRatio = snapshot.ratio,
                        originalScrollY = snapshot.scrollY,
                        historyWritesSuppressed = true,
                        hapticsAndSoundSuppressed = true
                    ),
                    modes = collectedModes.toList()
                )
                _uiState.value = BenchmarkUiState(running = false)
                runJob = null
            }
        }
    }

    private suspend fun runSingleMode(
        spec: BenchmarkModeSpec,
        modeNumber: Int,
        totalModes: Int,
        baseSettings: ReaderSettings,
        jankBudgetMs: Double,
        dispatchPageFlip: (Int) -> Unit,
        dispatchScrollFraction: (Float) -> Unit
    ): BenchmarkModeReport {
        val loadStartMs = SystemClock.uptimeMillis()
        updateUi(modeNumber, totalModes, spec.label, "Loading mode…", 0, BENCHMARK_MEASURED_ACTIONS, null)

        val presented = CompletableDeferred<ReaderMode>()
        pendingPresentedDeferred = presented

        val targetSettings = baseSettings.copy(
            readingMode = spec.readerMode,
            pageTurnStyle = spec.pageTurnStyle ?: baseSettings.pageTurnStyle,
            pageTurnSound = false,
            gestures = baseSettings.gestures.copy(turnHaptics = false)
        )
        val sameModeAlreadyActive = overrideSettings?.readingMode == spec.readerMode ||
            (overrideSettings == null && baseSettings.readingMode == spec.readerMode)
        overrideSettings = targetSettings

        if (!sameModeAlreadyActive) {
            withTimeoutOrNull(BENCHMARK_MODE_READY_TIMEOUT_MS) { presented.await() }
        }
        pendingPresentedDeferred = null
        // Allow layout, images, and column count to settle before baseline sampling.
        delay(if (sameModeAlreadyActive) 220L else 550L)
        val initialLoadAndSettleMs = (SystemClock.uptimeMillis() - loadStartMs).coerceAtLeast(0L)

        val stageCollector = BenchmarkStageCollector(jankBudgetMs)
        val baselineCollector = BenchmarkMetricBucket(jankBudgetMs)
        val captureLat = BenchmarkMetricBucket()
        val readyLat = BenchmarkMetricBucket()
        val completionLat = BenchmarkMetricBucket()

        val observedStyles = linkedMapOf<String, Int>()
        val observedBackends = linkedMapOf<String, Int>()
        val visitedPositions = linkedSetOf<Int>()

        val memoryBefore = captureBenchmarkMemorySnapshot()

        // Baseline idle sampling (excluded from action frameMetrics)
        updateUi(modeNumber, totalModes, spec.label, "Baseline idle…", 0, BENCHMARK_MEASURED_ACTIONS, null)
        activeStageCollector = null
        activeBaselineCollector = baselineCollector
        delay(BENCHMARK_BASELINE_IDLE_MS)
        activeBaselineCollector = null

        // Check axis compatibility truthfully — never label vertical scrolling as a Curl pass.
        if (spec.readerMode == ReaderMode.PAGED && lastObservedAxis.isLogicalScrollerX) {
            observedBackends[TurnBackend.LOGICAL_SCROLLER_X.id] = 1
            return BenchmarkModeReport(
                spec = spec,
                status = BenchmarkModeStatus.UNSUPPORTED,
                statusReason = "LOGICAL_SCROLLER_VERTICAL",
                selectedStyle = spec.pageTurnStyle?.name,
                effectiveStylesObserved = observedStyles,
                effectiveBackendsObserved = observedBackends,
                styleMatchedAllMeasured = false,
                warmupActionsExcluded = 0,
                measuredActionsRequested = BENCHMARK_MEASURED_ACTIONS,
                committedActions = 0,
                cancelledActions = 0,
                unsupportedActions = BENCHMARK_MEASURED_ACTIONS,
                errorActions = 0,
                timeoutActions = 0,
                forwardActions = 0,
                backwardActions = 0,
                uniquePositionsVisited = 0,
                initialLoadAndSettleMs = initialLoadAndSettleMs,
                baselineIdleFrames = baselineCollector.snapshot(),
                frames = stageCollector.snapshot(),
                captureLatencyMs = captureLat.snapshot(),
                readyLatencyMs = readyLat.snapshot(),
                turnCompletionLatencyMs = completionLat.snapshot(),
                memoryBefore = memoryBefore,
                memoryAfter = captureBenchmarkMemorySnapshot(),
                measuredActionsAttempted = 0,
                stoppedEarly = true,
                rejectionReasons = mapOf("UNSUPPORTED:LOGICAL_SCROLLER_VERTICAL" to 1)
            )
        }

        if (spec.readerMode == ReaderMode.PAGED && lastObservedTotalPages < 2) {
            return BenchmarkModeReport(
                spec = spec,
                status = BenchmarkModeStatus.UNSUPPORTED,
                statusReason = "INSUFFICIENT_PAGES (${lastObservedTotalPages})",
                selectedStyle = spec.pageTurnStyle?.name,
                effectiveStylesObserved = observedStyles,
                effectiveBackendsObserved = observedBackends,
                styleMatchedAllMeasured = false,
                warmupActionsExcluded = 0,
                measuredActionsRequested = BENCHMARK_MEASURED_ACTIONS,
                committedActions = 0,
                cancelledActions = 0,
                unsupportedActions = BENCHMARK_MEASURED_ACTIONS,
                errorActions = 0,
                timeoutActions = 0,
                forwardActions = 0,
                backwardActions = 0,
                uniquePositionsVisited = if (lastObservedTotalPages > 0) 1 else 0,
                initialLoadAndSettleMs = initialLoadAndSettleMs,
                baselineIdleFrames = baselineCollector.snapshot(),
                frames = stageCollector.snapshot(),
                captureLatencyMs = captureLat.snapshot(),
                readyLatencyMs = readyLat.snapshot(),
                turnCompletionLatencyMs = completionLat.snapshot(),
                memoryBefore = memoryBefore,
                memoryAfter = captureBenchmarkMemorySnapshot(),
                measuredActionsAttempted = 0,
                stoppedEarly = true,
                rejectionReasons = mapOf("UNSUPPORTED:INSUFFICIENT_PAGES" to 1)
            )
        }

        var committed = 0
        var cancelledCount = 0
        var unsupported = 0
        var errors = 0
        var timeouts = 0
        var forwardCount = 0
        var backwardCount = 0
        var allMatched = true
        var warmupsDone = 0
        var measuredAttempted = 0
        val rejectionReasons = linkedMapOf<String, Int>()
        val failureTracker = BenchmarkFailureTracker()

        if (spec.actionKind == BenchmarkActionKind.SCROLL_STEP) {
            val warmupPlan = buildFlowScrollPlan(lastObservedRatio, BENCHMARK_WARMUP_ACTIONS)
            for (i in warmupPlan.indices) {
                updateUi(modeNumber, totalModes, spec.label, "Warm-up ${i + 1}/$BENCHMARK_WARMUP_ACTIONS", 0, BENCHMARK_MEASURED_ACTIONS, null)
                val wOk = performScrollStep(warmupPlan[i], dispatchScrollFraction)
                warmupsDone++
                if (wOk) {
                    failureTracker.recordSuccess()
                } else if (failureTracker.recordFailure("TIMEOUT")) {
                    break
                }
                delay(90L)
            }

            if (!failureTracker.stoppedEarly) {
                activeStageCollector = stageCollector
                val plan = buildFlowScrollPlan(lastObservedRatio, BENCHMARK_MEASURED_ACTIONS)
                var prevRatio = lastObservedRatio
                for ((i, targetRatio) in plan.withIndex()) {
                    measuredAttempted++
                    if (targetRatio >= prevRatio) forwardCount++ else backwardCount++
                    prevRatio = targetRatio
                    val startMs = SystemClock.uptimeMillis()
                    val ok = performScrollStep(targetRatio, dispatchScrollFraction)
                    val elapsed = (SystemClock.uptimeMillis() - startMs).coerceAtLeast(0L).toDouble()
                    if (ok) {
                        committed++
                        completionLat.addMs(elapsed)
                        observedBackends["FLOW_SCROLLER"] = (observedBackends["FLOW_SCROLLER"] ?: 0) + 1
                        visitedPositions.add((targetRatio * 100f).toInt())
                        failureTracker.recordSuccess()
                    } else {
                        timeouts++
                        allMatched = false
                        rejectionReasons["TIMEOUT"] = (rejectionReasons["TIMEOUT"] ?: 0) + 1
                        if (failureTracker.recordFailure("TIMEOUT")) {
                            updateUi(
                                modeNumber,
                                totalModes,
                                spec.label,
                                "Stopped early: repeated TIMEOUT",
                                measuredAttempted,
                                BENCHMARK_MEASURED_ACTIONS,
                                buildLiveSummary(stageCollector, jankBudgetMs)
                            )
                            break
                        }
                    }
                    updateUi(
                        modeNumber,
                        totalModes,
                        spec.label,
                        "Measuring ${i + 1}/$BENCHMARK_MEASURED_ACTIONS",
                        i + 1,
                        BENCHMARK_MEASURED_ACTIONS,
                        buildLiveSummary(stageCollector, jankBudgetMs)
                    )
                    delay(65L)
                }
                activeStageCollector = null
            }
        } else {
            val targetStyle = spec.pageTurnStyle ?: PageTurnStyle.SLIDE
            fun failureSignature(record: TurnTelemetryRecord?): String? {
                if (record == null) return "TIMEOUT"
                if (record.outcome != TurnOutcome.COMMITTED) {
                    return "${record.outcome.name}:${record.reason.name}"
                }
                if (!didTelemetryMatchSelectedStyle(targetStyle, record)) {
                    return "STYLE_MISMATCH:${record.effectiveStyle?.name ?: "NONE"}:${record.backend.id}"
                }
                return null
            }
            val warmupDirs = buildBenchmarkActionPlan(lastObservedTotalPages, lastObservedPage, BENCHMARK_WARMUP_ACTIONS)
            for (i in warmupDirs.indices) {
                updateUi(modeNumber, totalModes, spec.label, "Warm-up ${i + 1}/$BENCHMARK_WARMUP_ACTIONS", 0, BENCHMARK_MEASURED_ACTIONS, null)
                val wRecord = performPagedTurn(warmupDirs[i], dispatchPageFlip)
                warmupsDone++
                val wFailure = failureSignature(wRecord)
                if (wFailure == null) {
                    failureTracker.recordSuccess()
                } else if (failureTracker.recordFailure(wFailure)) {
                    break
                }
                delay(90L)
            }

            if (!failureTracker.stoppedEarly) {
                activeStageCollector = stageCollector
                val plan = buildBenchmarkActionPlan(lastObservedTotalPages, lastObservedPage, BENCHMARK_MEASURED_ACTIONS)
                for ((i, dir) in plan.withIndex()) {
                    measuredAttempted++
                    if (dir == TurnDirection.NEXT) forwardCount++ else backwardCount++
                    val startMs = SystemClock.uptimeMillis()
                    val record = performPagedTurn(dir, dispatchPageFlip)
                    val elapsedMs = (SystemClock.uptimeMillis() - startMs).coerceAtLeast(0L).toDouble()

                    val failureSig: String?
                    if (record == null) {
                        timeouts++
                        allMatched = false
                        failureSig = "TIMEOUT"
                        rejectionReasons[failureSig] = (rejectionReasons[failureSig] ?: 0) + 1
                    } else {
                        val effStyle = record.effectiveStyle?.name ?: "NONE_EFFECTIVE"
                        observedStyles[effStyle] = (observedStyles[effStyle] ?: 0) + 1
                        observedBackends[record.backend.id] = (observedBackends[record.backend.id] ?: 0) + 1
                        when (record.outcome) {
                            TurnOutcome.COMMITTED -> {
                                committed++
                                visitedPositions.add(record.toPage)
                                // Include only successful committed actions in latency summaries.
                                if (record.captureDurationMs > 0L) captureLat.addMs(record.captureDurationMs.toDouble())
                                if (record.readyLatencyMs > 0L) readyLat.addMs(record.readyLatencyMs.toDouble())
                                completionLat.addMs(
                                    if (record.totalDurationMs > 0L) record.totalDurationMs.toDouble() else elapsedMs
                                )
                                failureSig = failureSignature(record)
                                if (failureSig != null) {
                                    allMatched = false
                                    rejectionReasons[failureSig] = (rejectionReasons[failureSig] ?: 0) + 1
                                }
                            }
                            TurnOutcome.CANCELLED -> {
                                cancelledCount++
                                allMatched = false
                                failureSig = "${record.outcome.name}:${record.reason.name}"
                                rejectionReasons[failureSig] = (rejectionReasons[failureSig] ?: 0) + 1
                            }
                            TurnOutcome.UNSUPPORTED -> {
                                unsupported++
                                allMatched = false
                                failureSig = "${record.outcome.name}:${record.reason.name}"
                                rejectionReasons[failureSig] = (rejectionReasons[failureSig] ?: 0) + 1
                            }
                            TurnOutcome.ERROR -> {
                                errors++
                                allMatched = false
                                failureSig = "${record.outcome.name}:${record.reason.name}"
                                rejectionReasons[failureSig] = (rejectionReasons[failureSig] ?: 0) + 1
                            }
                        }
                    }

                    if (failureSig == null) {
                        failureTracker.recordSuccess()
                    } else if (failureTracker.recordFailure(failureSig)) {
                        updateUi(
                            modeNumber,
                            totalModes,
                            spec.label,
                            "Stopped early: $failureSig",
                            measuredAttempted,
                            BENCHMARK_MEASURED_ACTIONS,
                            buildLiveSummary(stageCollector, jankBudgetMs)
                        )
                        break
                    }
                    updateUi(
                        modeNumber,
                        totalModes,
                        spec.label,
                        "Measuring ${i + 1}/$BENCHMARK_MEASURED_ACTIONS",
                        i + 1,
                        BENCHMARK_MEASURED_ACTIONS,
                        buildLiveSummary(stageCollector, jankBudgetMs)
                    )
                    delay(50L)
                }
                activeStageCollector = null
            }
        }

        if (failureTracker.stoppedEarly && rejectionReasons.isEmpty()) {
            val sig = failureTracker.failFastSignature ?: "UNKNOWN"
            rejectionReasons["$sig (warmup)"] = failureTracker.consecutiveCount
        }

        val memoryAfter = captureBenchmarkMemorySnapshot()
        val status = when {
            !failureTracker.stoppedEarly && committed == BENCHMARK_MEASURED_ACTIONS && allMatched -> BenchmarkModeStatus.COMPLETED
            committed > 0 -> BenchmarkModeStatus.PARTIAL
            unsupported > 0 || failureTracker.failFastSignature?.startsWith("UNSUPPORTED:") == true -> BenchmarkModeStatus.UNSUPPORTED
            else -> BenchmarkModeStatus.FAILED
        }
        val topRejection = rejectionReasons.entries.maxByOrNull { it.value }
        val statusReason = when {
            status == BenchmarkModeStatus.COMPLETED -> "OK"
            failureTracker.stoppedEarly -> "FAIL_FAST: ${failureTracker.failFastSignature} (${failureTracker.consecutiveCount} consecutive)"
            timeouts > 0 -> "TIMEOUT ($timeouts)"
            errors > 0 -> "ERROR ($errors${topRejection?.let { ": ${it.key}" } ?: ""})"
            unsupported > 0 -> "UNSUPPORTED ($unsupported${topRejection?.let { ": ${it.key}" } ?: ""})"
            !allMatched -> "STYLE_OR_BACKEND_MISMATCH"
            else -> "INCOMPLETE ($committed/$measuredAttempted)"
        }

        return BenchmarkModeReport(
            spec = spec,
            status = status,
            statusReason = statusReason,
            selectedStyle = spec.pageTurnStyle?.name,
            effectiveStylesObserved = observedStyles,
            effectiveBackendsObserved = observedBackends,
            styleMatchedAllMeasured = !failureTracker.stoppedEarly && allMatched && committed == BENCHMARK_MEASURED_ACTIONS,
            warmupActionsExcluded = warmupsDone,
            measuredActionsRequested = BENCHMARK_MEASURED_ACTIONS,
            committedActions = committed,
            cancelledActions = cancelledCount,
            unsupportedActions = unsupported,
            errorActions = errors,
            timeoutActions = timeouts,
            forwardActions = forwardCount,
            backwardActions = backwardCount,
            uniquePositionsVisited = visitedPositions.size,
            initialLoadAndSettleMs = initialLoadAndSettleMs,
            baselineIdleFrames = baselineCollector.snapshot(),
            frames = stageCollector.snapshot(),
            captureLatencyMs = captureLat.snapshot(),
            readyLatencyMs = readyLat.snapshot(),
            turnCompletionLatencyMs = completionLat.snapshot(),
            memoryBefore = memoryBefore,
            memoryAfter = memoryAfter,
            measuredActionsAttempted = measuredAttempted,
            stoppedEarly = failureTracker.stoppedEarly,
            rejectionReasons = rejectionReasons.toMap()
        )
    }

    private suspend fun performPagedTurn(
        direction: TurnDirection,
        dispatchPageFlip: (Int) -> Unit
    ): TurnTelemetryRecord? {
        val deferred = CompletableDeferred<TurnTelemetryRecord>()
        pendingTurnDeferred = deferred
        dispatchPageFlip(direction.delta)
        val result = withTimeoutOrNull(BENCHMARK_ACTION_TIMEOUT_MS) { deferred.await() }
        if (pendingTurnDeferred === deferred) pendingTurnDeferred = null
        // Clear capture phase flag after native turn settles.
        inCapturePhase = false
        return result
    }

    private suspend fun performScrollStep(
        targetRatio: Float,
        dispatchScrollFraction: (Float) -> Unit
    ): Boolean {
        val deferred = CompletableDeferred<Float>()
        pendingScrollDeferred = deferred
        dispatchScrollFraction(targetRatio)
        val settled = withTimeoutOrNull(BENCHMARK_ACTION_TIMEOUT_MS) {
            var current = deferred
            while (true) {
                val reported = current.await()
                if (abs(reported - targetRatio) <= 0.12f) {
                    return@withTimeoutOrNull true
                }
                val next = CompletableDeferred<Float>()
                pendingScrollDeferred = next
                current = next
            }
            @Suppress("UNREACHABLE_CODE")
            false
        } ?: false
        pendingScrollDeferred = null
        return settled
    }

    private fun attachFrameMetricsListener(window: Window?) {
        detachFrameMetricsListener()
        if (window == null) return
        val listener = Window.OnFrameMetricsAvailableListener { _, metrics, droppedReports ->
            val total = metrics.getMetric(FrameMetrics.TOTAL_DURATION)
            val draw = metrics.getMetric(FrameMetrics.DRAW_DURATION)
            val layout = metrics.getMetric(FrameMetrics.LAYOUT_MEASURE_DURATION)
            val anim = metrics.getMetric(FrameMetrics.ANIMATION_DURATION)
            val sync = metrics.getMetric(FrameMetrics.SYNC_DURATION)
            val cmd = metrics.getMetric(FrameMetrics.COMMAND_ISSUE_DURATION)
            val swap = metrics.getMetric(FrameMetrics.SWAP_BUFFERS_DURATION)
            val unknown = metrics.getMetric(FrameMetrics.UNKNOWN_DELAY_DURATION)

            activeBaselineCollector?.addNs(total, droppedReports)
            activeStageCollector?.recordFrame(
                totalNs = total,
                drawNs = draw,
                layoutMeasureNs = layout,
                animationNs = anim,
                syncNs = sync,
                commandIssueNs = cmd,
                swapBuffersNs = swap,
                unknownDelayNs = unknown,
                droppedReports = droppedReports,
                isCapturePhase = inCapturePhase
            )
        }
        val ok = runCatching {
            window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
        }.isSuccess
        if (ok) {
            frameListenerWindow = window
            frameListener = listener
        }
    }

    private fun detachFrameMetricsListener() {
        val w = frameListenerWindow
        val l = frameListener
        frameListenerWindow = null
        frameListener = null
        if (w != null && l != null) {
            runCatching { w.removeOnFrameMetricsAvailableListener(l) }
        }
    }

    private fun updateUi(
        modeIndex: Int,
        totalModes: Int,
        modeLabel: String,
        phaseLabel: String,
        actionCurrent: Int,
        actionTotal: Int,
        liveSummary: String?
    ) {
        val now = SystemClock.uptimeMillis()
        val prev = _uiState.value
        val force = actionCurrent == 0 || actionCurrent == actionTotal || prev.modeIndex != modeIndex
        if (!force && now - lastUiUpdateMs < 1_000L) return
        lastUiUpdateMs = now
        _uiState.value = BenchmarkUiState(
            running = true,
            modeIndex = modeIndex,
            totalModes = totalModes,
            modeLabel = modeLabel,
            phaseLabel = phaseLabel,
            actionCurrent = actionCurrent,
            actionTotal = actionTotal,
            liveSummary = liveSummary ?: prev.liveSummary
        )
    }

    private fun buildLiveSummary(collector: BenchmarkStageCollector, budgetMs: Double): String {
        val s = collector.totalAll.snapshot()
        if (s.samples == 0L) return "Waiting for UI frame metrics…"
        val p95 = s.p95UpperMs?.let { if (it == BENCHMARK_OVERFLOW_BUCKET_MS) ">250" else "$it" } ?: "—"
        return String.format(
            Locale.US,
            "frames %d · p95 %s ms · >%.1f ms %d · missed %d",
            s.samples,
            p95,
            budgetMs,
            s.overBudgetCount,
            s.droppedReports
        )
    }
}
