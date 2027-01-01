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

/**
 * Lifecycle-owned controller for the separate 7-mode **Chapter Transitions** benchmark.
 *
 * Strictly isolated from [ReaderBenchmarkController] (within-chapter turns) so fast
 * intra-chapter turns never mask slow, broken, flashing, or unretained chapter crossings.
 */
internal class ChapterTransitionBenchmarkController {
    private val _uiState = MutableStateFlow(
        BenchmarkUiState(titlePrefix = "Chapter Transitions")
    )
    val uiState: StateFlow<BenchmarkUiState> = _uiState.asStateFlow()

    var overrideSettings by mutableStateOf<ReaderSettings?>(null)
        private set

    var activeReport by mutableStateOf<ChapterTransitionBenchmarkReport?>(null)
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
    private var activeCrossingFrameCount: Long = 0L

    @Volatile
    private var activeCrossingOverBudget: Long = 0L

    @Volatile
    private var activeCrossingMissedReports: Long = 0L

    @Volatile
    private var activeCrossingBudgetMs: Double = 16.667

    @Volatile
    private var inCapturePhase: Boolean = false

    @Volatile
    private var expectedChapterIndex: Int = -1

    @Volatile
    private var expectedEdge: ChapterExpectedEdge? = null

    @Volatile
    private var crossingActive: Boolean = false

    @Volatile
    private var currentRenderedChapterIndex: Int = -1

    @Volatile
    private var lastObservedPage: Int = 0

    @Volatile
    private var lastObservedTotalPages: Int = 1

    @Volatile
    private var lastObservedRatio: Float = 0f

    @Volatile
    private var lastObservedAxis: ReaderAxisState = ReaderAxisState.forMode(ReaderMode.SCROLL)

    @Volatile
    private var lastChapterLoadMeta: ChapterLoadMeta? = null

    @Volatile
    private var pendingPresentedDeferred: CompletableDeferred<ReaderMode>? = null

    @Volatile
    private var pendingLoadFailedDeferred: CompletableDeferred<EffectiveTurnReason>? = null

    @Volatile
    private var lastCrossingBeginEvent: ChapterSurfaceEvent.BeginLoad? = null

    @Volatile
    private var lastCrossingAcceptedEvent: ChapterSurfaceEvent.DocumentAccepted? = null

    @Volatile
    private var lastCrossingPresentedEvent: ChapterSurfaceEvent.Presented? = null

    @Volatile
    private var lastCrossingTurnTelemetry: TurnTelemetryRecord? = null

    @Volatile
    private var lastCrossingFlashReasons: MutableList<String> = mutableListOf()

    @Volatile
    private var lastCrossingFlashCount: Int = 0

    @Volatile
    private var lastUiUpdateMs: Long = 0L

    fun dismissReport() {
        activeReport = null
    }

    fun setCapturePhase(active: Boolean) {
        inCapturePhase = active
    }

    fun onAxisStateChanged(axis: ReaderAxisState) {
        lastObservedAxis = axis
    }

    fun onPageStateChanged(chapterIndex: Int, page: Int, total: Int) {
        val ratio = if (total > 1) page.toFloat() / (total - 1) else 0f
        if (crossingActive) {
            recordIntermediateSample(
                chapterIndex = chapterIndex,
                isPaged = true,
                isLogicalScrollerX = lastObservedAxis.isLogicalScrollerX,
                page = page,
                totalPages = total,
                ratio = ratio
            )
        }
        currentRenderedChapterIndex = chapterIndex
        lastObservedPage = page
        lastObservedTotalPages = total.coerceAtLeast(1)
    }

    fun onScrollFractionChanged(chapterIndex: Int, ratio: Float) {
        val safe = ratio.coerceIn(0f, 1f)
        if (crossingActive) {
            recordIntermediateSample(
                chapterIndex = chapterIndex,
                isPaged = false,
                isLogicalScrollerX = lastObservedAxis.isLogicalScrollerX,
                page = lastObservedPage,
                totalPages = lastObservedTotalPages,
                ratio = safe
            )
        }
        currentRenderedChapterIndex = chapterIndex
        lastObservedRatio = safe
    }

    fun onDocumentPresented(chapterIndex: Int, mode: ReaderMode) {
        currentRenderedChapterIndex = chapterIndex
        if (crossingActive && chapterIndex != expectedChapterIndex && expectedChapterIndex >= 0) {
            recordFlash(ChapterFlashReason.WRONG_CHAPTER_VISIBLE)
        }
        if (!crossingActive || chapterIndex == expectedChapterIndex || expectedChapterIndex < 0) {
            pendingPresentedDeferred?.complete(mode)
        }
    }

    fun onChapterLoadMeta(meta: ChapterLoadMeta) {
        lastChapterLoadMeta = meta
    }

    fun onTurnTelemetry(record: TurnTelemetryRecord) {
        if (crossingActive && record.targetKind != TurnTargetKind.SAME_CHAPTER) {
            lastCrossingTurnTelemetry = record
        }
    }

    fun onSurfaceEvent(event: ChapterSurfaceEvent) {
        if (!crossingActive) return
        when (event) {
            is ChapterSurfaceEvent.BeginLoad -> {
                lastCrossingBeginEvent = event
                if (!event.retainedPreviousView) {
                    recordFlash(ChapterFlashReason.OLD_PAGE_NOT_RETAINED)
                }
                if (event.blockerMessageVisible && event.retainedPreviousView) {
                    recordFlash(ChapterFlashReason.BLOCKER_OVER_OLD_PAGE)
                }
            }
            is ChapterSurfaceEvent.DocumentAccepted -> {
                lastCrossingAcceptedEvent = event
            }
            is ChapterSurfaceEvent.Presented -> {
                lastCrossingPresentedEvent = event
            }
            is ChapterSurfaceEvent.LoadFailed -> {
                pendingLoadFailedDeferred?.complete(event.reason)
            }
        }
    }

    @Synchronized
    private fun recordFlash(reason: ChapterFlashReason) {
        lastCrossingFlashCount++
        if (reason.id !in lastCrossingFlashReasons) {
            lastCrossingFlashReasons.add(reason.id)
        }
    }

    private fun recordIntermediateSample(
        chapterIndex: Int,
        isPaged: Boolean,
        isLogicalScrollerX: Boolean,
        page: Int,
        totalPages: Int,
        ratio: Float
    ) {
        val targetCh = expectedChapterIndex
        val edge = expectedEdge ?: return
        if (targetCh < 0) return
        if (chapterIndex != targetCh) {
            // Normal outgoing page samples before destination commit are expected; only count
            // samples once the destination has started presenting or if zero pages appear.
            if (lastCrossingPresentedEvent != null) {
                recordFlash(ChapterFlashReason.WRONG_CHAPTER_VISIBLE)
            }
            return
        }
        if (isPaged && !isLogicalScrollerX && totalPages <= 0) {
            recordFlash(ChapterFlashReason.BLANK_OR_ZERO_PAGES)
            return
        }
        if (isWrongEdgeFlash(edge, isPaged, isLogicalScrollerX, page, totalPages, ratio)) {
            recordFlash(ChapterFlashReason.WRONG_EDGE_PROVISIONAL)
        }
    }

    fun cancel(reason: String = "Cancelled by user") {
        val job = runJob ?: return
        _uiState.value = _uiState.value.copy(phaseLabel = "Cancelling & restoring…")
        pendingPresentedDeferred?.cancel(CancellationException(reason))
        pendingLoadFailedDeferred?.cancel(CancellationException(reason))
        job.cancel(CancellationException(reason))
    }

    fun start(
        scope: CoroutineScope,
        activity: Activity?,
        snapshot: BenchmarkRestoreSnapshot,
        currentAxis: ReaderAxisState,
        currentTotalPages: Int,
        clearNeighborCache: () -> Unit,
        selectChapterForBenchmark: (chapterIndex: Int, jumpToEnd: Boolean) -> Unit,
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
        currentRenderedChapterIndex = snapshot.chapterIndex

        val startedAtEpochMs = System.currentTimeMillis()
        val window = activity?.window
        val (refreshHz, refreshMeasured) = resolveDisplayRefreshHz(window)
        val jankBudgetMs = computeJankBudgetMs(refreshHz)
        activeCrossingBudgetMs = jankBudgetMs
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

        val plan = buildChapterCrossingPlan(snapshot.chapterIndex, snapshot.chapterCount)
        _uiState.value = BenchmarkUiState(
            running = true,
            titlePrefix = "Chapter Transitions",
            modeIndex = 0,
            totalModes = BenchmarkModeSpec.entries.size,
            modeLabel = "Preparing",
            phaseLabel = "Starting chapter transitions benchmark…",
            actionTotal = plan.size.coerceAtLeast(1)
        )

        val collectedModes = mutableListOf<ChapterTransitionModeReport>()
        val openedChaptersInSession = linkedSetOf(snapshot.chapterIndex)
        var cancelled = false
        var cancelReason: String? = null

        runJob = scope.launch {
            try {
                awaitViewportSaves()
                attachFrameMetricsListener(window)
                for ((idx, spec) in BenchmarkModeSpec.entries.withIndex()) {
                    val modeReport = runSingleMode(
                        spec = spec,
                        modeNumber = idx + 1,
                        totalModes = BenchmarkModeSpec.entries.size,
                        baseSettings = snapshot.settings,
                        plan = plan,
                        openedChaptersInSession = openedChaptersInSession,
                        jankBudgetMs = jankBudgetMs,
                        clearNeighborCache = clearNeighborCache,
                        selectChapterForBenchmark = selectChapterForBenchmark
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
                crossingActive = false
                detachFrameMetricsListener()
                activeStageCollector = null
                pendingPresentedDeferred = null
                pendingLoadFailedDeferred = null
                inCapturePhase = false

                runCatching {
                    overrideSettings = null
                    setChromeVisible(snapshot.showChrome)
                    setFollowEnabled(snapshot.followEnabled)
                    setAutoScroll(snapshot.autoScrollRequested)
                    onRestored(snapshot)
                }

                val isPartial = true // Remains partial until actual post-restore presentation is observed.
                activeReport = ChapterTransitionBenchmarkReport(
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
                    coverageSummary = buildChapterCoverageSummary(collectedModes),
                    modes = collectedModes.toList()
                )
                _uiState.value = BenchmarkUiState(running = false, titlePrefix = "Chapter Transitions")
                runJob = null
            }
        }
    }

    private suspend fun runSingleMode(
        spec: BenchmarkModeSpec,
        modeNumber: Int,
        totalModes: Int,
        baseSettings: ReaderSettings,
        plan: List<ChapterCrossingPlanStep>,
        openedChaptersInSession: MutableSet<Int>,
        jankBudgetMs: Double,
        clearNeighborCache: () -> Unit,
        selectChapterForBenchmark: (chapterIndex: Int, jumpToEnd: Boolean) -> Unit
    ): ChapterTransitionModeReport {
        val stageCollector = BenchmarkStageCollector(jankBudgetMs)
        val coldLat = BenchmarkMetricBucket()
        val warmLat = BenchmarkMetricBucket()
        val fwdLat = BenchmarkMetricBucket()
        val bwdLat = BenchmarkMetricBucket()
        val dataLat = BenchmarkMetricBucket()
        val readyLat = BenchmarkMetricBucket()
        val observedStyles = linkedMapOf<String, Int>()
        val observedBackends = linkedMapOf<String, Int>()
        val categoriesObserved = linkedMapOf<String, Int>()
        val records = mutableListOf<ChapterCrossingRecord>()
        val memoryBefore = captureBenchmarkMemorySnapshot()

        if (plan.isEmpty()) {
            return ChapterTransitionModeReport(
                spec = spec,
                status = BenchmarkModeStatus.UNSUPPORTED,
                statusReason = "SINGLE_CHAPTER_BOOK",
                selectedStyle = spec.pageTurnStyle?.name,
                effectiveStylesObserved = emptyMap(),
                effectiveBackendsObserved = emptyMap(),
                crossingsAttempted = 0,
                crossingsCommitted = 0,
                crossingsFailed = 0,
                crossingsTimedOut = 0,
                crossingsUnsupported = 1,
                forwardCount = 0,
                backwardCount = 0,
                coldCount = 0,
                warmCount = 0,
                oldPageRetainedCount = 0,
                blockerOverOldPageCount = 0,
                edgeMatches = 0,
                incorrectPageFlashTotal = 0,
                categoriesObserved = emptyMap(),
                coldTransitionLatencyMs = coldLat.snapshot(),
                warmTransitionLatencyMs = warmLat.snapshot(),
                forwardTransitionLatencyMs = fwdLat.snapshot(),
                backwardTransitionLatencyMs = bwdLat.snapshot(),
                dataLoadLatencyMs = dataLat.snapshot(),
                destinationReadyLatencyMs = readyLat.snapshot(),
                frames = stageCollector.snapshot(),
                memoryBefore = memoryBefore,
                memoryAfter = captureBenchmarkMemorySnapshot(),
                crossings = emptyList(),
                stoppedEarly = true
            )
        }

        updateUi(modeNumber, totalModes, spec.label, "Switching mode…", 0, plan.size, null)
        val modePresented = CompletableDeferred<ReaderMode>()
        pendingPresentedDeferred = modePresented
        val sameMode = overrideSettings?.readingMode == spec.readerMode ||
            (overrideSettings == null && baseSettings.readingMode == spec.readerMode)
        overrideSettings = baseSettings.copy(
            readingMode = spec.readerMode,
            pageTurnStyle = spec.pageTurnStyle ?: baseSettings.pageTurnStyle,
            pageTurnSound = false,
            gestures = baseSettings.gestures.copy(turnHaptics = false)
        )
        if (!sameMode) {
            withTimeoutOrNull(BENCHMARK_MODE_READY_TIMEOUT_MS) { modePresented.await() }
        }
        pendingPresentedDeferred = null
        delay(if (sameMode) 200L else 500L)

        val failureTracker = BenchmarkFailureTracker()
        var committed = 0
        var failed = 0
        var timedOut = 0
        var unsupported = 0
        var forwardCount = 0
        var backwardCount = 0
        var coldCount = 0
        var warmCount = 0
        var retainedCount = 0
        var blockerOverOldCount = 0
        var edgeMatches = 0
        var flashTotal = 0

        for ((stepIdx, step) in plan.withIndex()) {
            // Ensure starting chapter matches step.fromChapterIndex before measuring crossing.
            if (currentRenderedChapterIndex != step.fromChapterIndex) {
                prepareChapterSilently(step.fromChapterIndex, selectChapterForBenchmark)
            }
            val wasOpenedBefore = step.toChapterIndex in openedChaptersInSession
            if (step.clearCacheBefore) {
                clearNeighborCache()
                delay(40L)
            }

            updateUi(
                modeNumber,
                totalModes,
                spec.label,
                "${step.direction.id} ${step.intendedCacheLabel} ch ${step.fromChapterIndex + 1}→${step.toChapterIndex + 1}",
                stepIdx,
                plan.size,
                buildLiveSummary(stageCollector, jankBudgetMs)
            )

            // Reset per-crossing observers
            lastCrossingBeginEvent = null
            lastCrossingAcceptedEvent = null
            lastCrossingPresentedEvent = null
            lastCrossingTurnTelemetry = null
            synchronized(this) {
                lastCrossingFlashReasons = mutableListOf()
                lastCrossingFlashCount = 0
            }
            activeCrossingFrameCount = 0L
            activeCrossingOverBudget = 0L
            activeCrossingMissedReports = 0L
            val metaBefore = lastChapterLoadMeta?.requestId ?: -1L
            expectedChapterIndex = step.toChapterIndex
            expectedEdge = step.expectedEdge
            val presentedDeferred = CompletableDeferred<ReaderMode>()
            val failedDeferred = CompletableDeferred<EffectiveTurnReason>()
            pendingPresentedDeferred = presentedDeferred
            pendingLoadFailedDeferred = failedDeferred
            activeStageCollector = stageCollector
            crossingActive = true

            val dispatchUptimeMs = SystemClock.uptimeMillis()
            selectChapterForBenchmark(step.toChapterIndex, step.expectedEdge == ChapterExpectedEdge.END)

            val presentResult = withTimeoutOrNull(CHAPTER_BENCHMARK_CROSSING_TIMEOUT_MS) {
                presentedDeferred.await()
            }
            val loadFailedReason = if (failedDeferred.isCompleted) {
                runCatching { failedDeferred.await() }.getOrNull()
            } else null

            // Allow one brief frame cycle for bridge page/ratio callback after visual present.
            if (presentResult != null) {
                delay(CHAPTER_BENCHMARK_SETTLE_DELAY_MS)
            }

            val totalMs = (SystemClock.uptimeMillis() - dispatchUptimeMs).coerceAtLeast(0L)
            crossingActive = false
            activeStageCollector = null
            pendingPresentedDeferred = null
            pendingLoadFailedDeferred = null

            val loadMeta = lastChapterLoadMeta?.takeIf { it.requestId != metaBefore && it.chapterIndex == step.toChapterIndex }
            val cacheStatus = when {
                loadMeta?.cacheHit == true -> ChapterCacheStatus.WARM_CACHED
                step.clearCacheBefore -> ChapterCacheStatus.COLD
                wasOpenedBefore -> ChapterCacheStatus.WARM_REOPENED
                else -> ChapterCacheStatus.COLD
            }
            openedChaptersInSession.add(step.toChapterIndex)

            val beginEv = lastCrossingBeginEvent
            val acceptEv = lastCrossingAcceptedEvent
            val presentEv = lastCrossingPresentedEvent
            val surfaceLoadToAccept = if (beginEv != null && acceptEv != null) {
                (acceptEv.uptimeMs - beginEv.uptimeMs).coerceAtLeast(0L)
            } else null
            val surfaceAcceptToPresent = if (acceptEv != null && presentEv != null) {
                (presentEv.uptimeMs - acceptEv.uptimeMs).coerceAtLeast(0L)
            } else null

            val retained = beginEv?.retainedPreviousView ?: false
            val compositorHeld = (beginEv?.compositorHeldVisible == true) || (presentEv?.compositorHeldVisible == true)
            val blockerOverOld = beginEv?.blockerMessageVisible == true && retained

            val turnRec = lastCrossingTurnTelemetry
            val axisState = lastObservedAxis
            val isLogical = axisState.isLogicalScrollerX
            val isPaged = spec.readerMode == ReaderMode.PAGED && !isLogical

            val effectiveStyle = when {
                spec.readerMode == ReaderMode.SCROLL -> null
                isLogical -> null
                turnRec != null -> turnRec.effectiveStyle?.name
                else -> null
            }
            val effectiveBackend = when {
                spec.readerMode == ReaderMode.SCROLL -> "FLOW_CHAPTER_SURFACE"
                isLogical -> TurnBackend.LOGICAL_SCROLLER_X.id
                turnRec != null -> turnRec.backend.id
                else -> "DIRECT_CHAPTER_LOAD"
            }
            val animExercised = turnRec != null && turnRec.effectiveStyle != null

            val edgeOk = if (presentResult != null) {
                matchesExpectedChapterEdge(
                    expectedEdge = step.expectedEdge,
                    isPaged = isPaged,
                    isLogicalScrollerX = isLogical,
                    page = lastObservedPage,
                    totalPages = lastObservedTotalPages,
                    ratio = lastObservedRatio
                )
            } else false

            val flashReasonsCopy: List<String>
            val flashCountCopy: Int
            synchronized(this) {
                flashReasonsCopy = lastCrossingFlashReasons.toList()
                flashCountCopy = lastCrossingFlashCount
            }

            val outcome: ChapterCrossingOutcome
            val reason: String
            when {
                loadFailedReason != null -> {
                    outcome = ChapterCrossingOutcome.FAILED
                    reason = loadFailedReason.name
                    failed++
                }
                presentResult == null -> {
                    outcome = ChapterCrossingOutcome.TIMEOUT
                    reason = "CROSSING_TIMEOUT"
                    timedOut++
                }
                spec.readerMode == ReaderMode.PAGED && isLogical -> {
                    outcome = ChapterCrossingOutcome.UNSUPPORTED
                    reason = "LOGICAL_SCROLLER_VERTICAL"
                    unsupported++
                }
                else -> {
                    outcome = ChapterCrossingOutcome.COMMITTED
                    reason = if (edgeOk) "OK" else "EDGE_MISMATCH"
                    committed++
                }
            }

            if (step.direction == ChapterTransitionDirection.FORWARD) forwardCount++ else backwardCount++
            if (cacheStatus == ChapterCacheStatus.COLD) coldCount++ else warmCount++
            if (retained) retainedCount++
            if (blockerOverOld) blockerOverOldCount++
            if (edgeOk) edgeMatches++
            flashTotal += flashCountCopy

            observedBackends[effectiveBackend] = (observedBackends[effectiveBackend] ?: 0) + 1
            effectiveStyle?.let { observedStyles[it] = (observedStyles[it] ?: 0) + 1 }
            loadMeta?.category?.id?.let { categoriesObserved[it] = (categoriesObserved[it] ?: 0) + 1 }

            // Record latency strictly for committed crossings so failures never skew percentiles.
            if (outcome == ChapterCrossingOutcome.COMMITTED) {
                if (cacheStatus == ChapterCacheStatus.COLD) coldLat.addMs(totalMs.toDouble())
                else warmLat.addMs(totalMs.toDouble())
                if (step.direction == ChapterTransitionDirection.FORWARD) fwdLat.addMs(totalMs.toDouble())
                else bwdLat.addMs(totalMs.toDouble())
                loadMeta?.loadDurationMs?.takeIf { it >= 0L }?.let { dataLat.addMs(it.toDouble()) }
                val readyMs = if (surfaceLoadToAccept != null && surfaceAcceptToPresent != null) {
                    surfaceLoadToAccept + surfaceAcceptToPresent
                } else null
                readyMs?.let { readyLat.addMs(it.toDouble()) }
            }

            val rec = ChapterCrossingRecord(
                crossingIndex = stepIdx + 1,
                fromChapterIndex = step.fromChapterIndex,
                toChapterIndex = step.toChapterIndex,
                direction = step.direction,
                expectedEdge = step.expectedEdge,
                cacheStatus = cacheStatus,
                destinationCategory = loadMeta?.category,
                destinationImageCount = loadMeta?.imageCount,
                destinationAxis = axisState.axis.jsName,
                outcome = outcome,
                reason = reason,
                selectedStyle = spec.pageTurnStyle?.name,
                effectiveStyle = effectiveStyle,
                effectiveBackend = effectiveBackend,
                animationExercised = animExercised,
                retainedPreviousView = retained,
                compositorHeldDuringLoad = compositorHeld,
                blockerMessageShownOverOldPage = blockerOverOld,
                dataLoadMs = loadMeta?.loadDurationMs,
                surfaceLoadToAcceptMs = surfaceLoadToAccept,
                surfaceAcceptToPresentMs = surfaceAcceptToPresent,
                totalTransitionMs = if (outcome == ChapterCrossingOutcome.COMMITTED) totalMs else null,
                settledPage = if (presentResult != null) lastObservedPage else null,
                settledTotalPages = if (presentResult != null) lastObservedTotalPages else null,
                settledRatio = if (presentResult != null) lastObservedRatio else null,
                startMarkerVisible = presentResult != null && matchesExpectedChapterEdge(
                    ChapterExpectedEdge.START, isPaged, isLogical, lastObservedPage, lastObservedTotalPages, lastObservedRatio
                ),
                endMarkerVisible = presentResult != null && matchesExpectedChapterEdge(
                    ChapterExpectedEdge.END, isPaged, isLogical, lastObservedPage, lastObservedTotalPages, lastObservedRatio
                ),
                edgeMatched = edgeOk,
                incorrectPageFlashCount = flashCountCopy,
                flashReasons = flashReasonsCopy,
                framesOverBudget = activeCrossingOverBudget,
                totalFrames = activeCrossingFrameCount,
                missedFrameReports = activeCrossingMissedReports
            )
            records.add(rec)

            val failureSig = when (outcome) {
                ChapterCrossingOutcome.COMMITTED -> null
                ChapterCrossingOutcome.UNSUPPORTED -> null // vertical chapters are informative, don't abort mode
                else -> "${outcome.id}:$reason"
            }
            if (failureSig == null) {
                failureTracker.recordSuccess()
            } else if (failureTracker.recordFailure(failureSig)) {
                break
            }
            delay(100L)
        }

        val memoryAfter = captureBenchmarkMemorySnapshot()
        val status = when {
            !failureTracker.stoppedEarly && committed + unsupported == plan.size && committed > 0 -> BenchmarkModeStatus.COMPLETED
            committed > 0 -> BenchmarkModeStatus.PARTIAL
            unsupported > 0 && failed == 0 && timedOut == 0 -> BenchmarkModeStatus.UNSUPPORTED
            else -> BenchmarkModeStatus.FAILED
        }
        val statusReason = when {
            status == BenchmarkModeStatus.COMPLETED && unsupported > 0 -> "OK ($unsupported vertical unsupported)"
            status == BenchmarkModeStatus.COMPLETED -> "OK"
            failureTracker.stoppedEarly -> "FAIL_FAST: ${failureTracker.failFastSignature} (${failureTracker.consecutiveCount} consecutive)"
            timedOut > 0 -> "TIMEOUT ($timedOut)"
            failed > 0 -> "FAILED ($failed)"
            unsupported > 0 -> "LOGICAL_SCROLLER_VERTICAL ($unsupported)"
            else -> "INCOMPLETE ($committed/${records.size})"
        }

        return ChapterTransitionModeReport(
            spec = spec,
            status = status,
            statusReason = statusReason,
            selectedStyle = spec.pageTurnStyle?.name,
            effectiveStylesObserved = observedStyles,
            effectiveBackendsObserved = observedBackends,
            crossingsAttempted = records.size,
            crossingsCommitted = committed,
            crossingsFailed = failed,
            crossingsTimedOut = timedOut,
            crossingsUnsupported = unsupported,
            forwardCount = forwardCount,
            backwardCount = backwardCount,
            coldCount = coldCount,
            warmCount = warmCount,
            oldPageRetainedCount = retainedCount,
            blockerOverOldPageCount = blockerOverOldCount,
            edgeMatches = edgeMatches,
            incorrectPageFlashTotal = flashTotal,
            categoriesObserved = categoriesObserved,
            coldTransitionLatencyMs = coldLat.snapshot(),
            warmTransitionLatencyMs = warmLat.snapshot(),
            forwardTransitionLatencyMs = fwdLat.snapshot(),
            backwardTransitionLatencyMs = bwdLat.snapshot(),
            dataLoadLatencyMs = dataLat.snapshot(),
            destinationReadyLatencyMs = readyLat.snapshot(),
            frames = stageCollector.snapshot(),
            memoryBefore = memoryBefore,
            memoryAfter = memoryAfter,
            crossings = records,
            stoppedEarly = failureTracker.stoppedEarly
        )
    }

    private suspend fun prepareChapterSilently(
        chapterIndex: Int,
        selectChapterForBenchmark: (chapterIndex: Int, jumpToEnd: Boolean) -> Unit
    ) {
        expectedChapterIndex = chapterIndex
        val deferred = CompletableDeferred<ReaderMode>()
        pendingPresentedDeferred = deferred
        selectChapterForBenchmark(chapterIndex, false)
        withTimeoutOrNull(CHAPTER_BENCHMARK_CROSSING_TIMEOUT_MS) { deferred.await() }
        pendingPresentedDeferred = null
        delay(160L)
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

            val collector = activeStageCollector
            if (collector != null) {
                collector.recordFrame(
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
                if (crossingActive) {
                    activeCrossingFrameCount++
                    if (total > 0L && (total / 1_000_000.0) > activeCrossingBudgetMs) {
                        activeCrossingOverBudget++
                    }
                    if (droppedReports > 0) activeCrossingMissedReports += droppedReports
                }
            }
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
        if (!force && now - lastUiUpdateMs < 500L) return
        lastUiUpdateMs = now
        _uiState.value = BenchmarkUiState(
            running = true,
            titlePrefix = "Chapter Transitions",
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
        if (s.samples == 0L) return "Waiting for chapter transition frames…"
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
