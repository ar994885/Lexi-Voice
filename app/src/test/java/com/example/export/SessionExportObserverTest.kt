package com.example.export

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SessionExportObserverTest {

    @Before
    fun setUp() {
        SessionExportHistory.clear()
    }

    @After
    fun tearDown() {
        SessionExportHistory.clear()
    }

    private fun sampleAudioConfig(title: String = "Book One") = ExportBatchConfig(
        sourceTitle = title,
        bookFileKey = "content://book/1",
        isDirectPath = false,
        coverPath = null,
        outputTreeUri = "content://tree/primary%3AAudiobooks",
        outputFolderName = "Audiobooks",
        chapters = listOf(ExportChapterRequest(0, "Chapter 1", "Chapter 1", "ch1.xhtml", wordCount = 100, estimatedMinutes = 1)),
        m4aMetadata = M4aMetadataConfig(),
        enginePackage = "com.example.tts",
        voiceName = "en-us",
        localeTag = "en-US"
    )

    private fun sampleCompileRequest(title: String = "Compiled Book") = M4bCompileRequest(
        sourceAudiobook = null,
        targetFolderUri = "content://tree/primary%3AM4b",
        isDirectFolder = false,
        chapters = listOf(
            M4bCompileChapterItem(0, "Ch 1", "ch1.mp3", "content://ch/1", false, 60_000L)
        ),
        metadata = M4aMetadataConfig(title = title, author = "Author"),
        coverPath = null,
        deleteSourceMp3s = false
    )

    @Test
    fun audioLifecycle_tracksGeneratingPausedResumeAndSingleTerminalRecord() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val audioFlow = MutableStateFlow(ExportProgressState(isCompleted = true)) // Already terminal at startup -> ignored
        val compileFlow = MutableStateFlow(M4bCompileProgressState())
        val epubFlow = MutableStateFlow<EditedBookExportUiState>(EditedBookExportUiState.Idle)
        var currentConfig: ExportBatchConfig? = sampleAudioConfig()

        val observer = SessionExportObserver(
            scope = scope,
            audioStateFlow = audioFlow,
            compileStateFlow = compileFlow,
            epubStateFlow = epubFlow,
            audioConfigProvider = { currentConfig },
            compileRequestProvider = { null }
        )
        observer.start()
        observer.start() // Idempotent: second call must not register a duplicate collector.
        runCurrent()
        assertTrue(SessionExportHistory.entries.value.isEmpty())
        assertTrue(observer.activeTasks.value.isEmpty())

        // Start running
        audioFlow.value = ExportProgressState(
            isRunning = true,
            currentChapterNumber = 1,
            totalChapters = 4,
            currentChapterTitle = "Chapter 1",
            batchProgressPercent = 25,
            outputFolderName = "Audiobooks"
        )
        runCurrent()
        val running = observer.activeTasks.value.single()
        assertEquals(ActiveExportPhase.GENERATING, running.phase)
        assertTrue(running.canPause)
        assertFalse(running.canResume)
        assertTrue(running.canCancel)
        assertEquals(25, running.progressPercent)

        // Pause
        audioFlow.value = audioFlow.value.copy(isPaused = true)
        runCurrent()
        val paused = observer.activeTasks.value.single()
        assertEquals(ActiveExportPhase.PAUSED, paused.phase)
        assertFalse(paused.canPause)
        assertTrue(paused.canResume)

        // Resume + config overwritten externally before completion (observer keeps start snapshot)
        currentConfig = sampleAudioConfig("Unrelated Later Book")
        audioFlow.value = audioFlow.value.copy(isPaused = false, batchProgressPercent = 80)
        runCurrent()
        assertEquals(ActiveExportPhase.GENERATING, observer.activeTasks.value.single().phase)

        // Finish + repeated terminal emissions must produce exactly one record
        audioFlow.value = ExportProgressState(
            isRunning = false,
            isCompleted = true,
            exportedFilesCount = 4,
            outputFolderName = "Audiobooks"
        )
        runCurrent()
        audioFlow.value = audioFlow.value.copy(batchProgressPercent = 100)
        runCurrent()

        assertTrue(observer.activeTasks.value.isEmpty())
        val entries = SessionExportHistory.entries.value
        assertEquals(1, entries.size)
        assertEquals("Book One", entries.single().name)
        assertEquals(ExportOutcome.DONE, entries.single().outcome)
        assertNull(entries.single().audiobookId)
        assertNull(entries.single().fileName)
        assertTrue(entries.single().isFolderDestination == true)
    }

    @Test
    fun compileLifecycle_neverAdvertisesPause_andSeparatesTwoConsecutiveIdenticalRuns() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val audioFlow = MutableStateFlow(ExportProgressState())
        val compileFlow = MutableStateFlow(M4bCompileProgressState())
        val epubFlow = MutableStateFlow<EditedBookExportUiState>(EditedBookExportUiState.Idle)
        val req = sampleCompileRequest("Same Title")

        val observer = SessionExportObserver(
            scope = scope,
            audioStateFlow = audioFlow,
            compileStateFlow = compileFlow,
            epubStateFlow = epubFlow,
            audioConfigProvider = { null },
            compileRequestProvider = { req }
        )
        observer.start()
        runCurrent()

        // Run 1: cancelled
        compileFlow.value = M4bCompileProgressState(isRunning = true, progressPercent = 30, statusText = "Muxing")
        runCurrent()
        val active1 = observer.activeTasks.value.single()
        assertEquals(ActiveExportPhase.BUILDING, active1.phase)
        assertFalse(active1.canPause)
        assertFalse(active1.canResume)
        assertTrue(active1.canCancel)

        compileFlow.value = M4bCompileProgressState(isRunning = false, isCancelled = true, errorMessage = "Cancelled")
        runCurrent()

        // Run 2: completed with exact same request & title
        compileFlow.value = M4bCompileProgressState(isRunning = true, progressPercent = 10, statusText = "Starting")
        runCurrent()
        val active2 = observer.activeTasks.value.single()
        assertNotEquals(active1.runId, active2.runId)

        compileFlow.value = M4bCompileProgressState(
            isRunning = false,
            isCompleted = true,
            createdAudiobookId = 88L,
            createdFileName = "Same Title.m4b"
        )
        runCurrent()

        assertTrue(observer.activeTasks.value.isEmpty())
        val entries = SessionExportHistory.entries.value
        assertEquals(2, entries.size)
        assertEquals(ExportOutcome.DONE, entries[0].outcome)
        assertEquals(88L, entries[0].audiobookId)
        assertEquals("Same Title.m4b", entries[0].fileName)
        assertNull(entries[0].onRetry)
        assertEquals(ExportOutcome.CANCELLED, entries[1].outcome)
        assertTrue(entries[1].onRetry != null)
    }

    @Test
    fun epubObserver_updatesValidationNoteWithoutDuplicate_andActiveTaskSurvivesHistoryCap() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val audioFlow = MutableStateFlow(ExportProgressState())
        val compileFlow = MutableStateFlow(M4bCompileProgressState())
        val epubFlow = MutableStateFlow<EditedBookExportUiState>(EditedBookExportUiState.Idle)

        val observer = SessionExportObserver(
            scope = scope,
            audioStateFlow = audioFlow,
            compileStateFlow = compileFlow,
            epubStateFlow = epubFlow
        )
        observer.start()
        runCurrent()

        // Fill terminal history past MAX_ENTRIES while EPUB validation is active
        epubFlow.value = EditedBookExportUiState.Validating(
            taskId = "epub_export_1",
            bookId = 1L,
            bookTitle = "Novel",
            destinationUriString = "content://docs/novel.epub",
            destinationName = "Novel (edited).epub",
            processedChapters = 12,
            checkMode = EditedEpubCheckMode.OFFICIAL
        )
        SessionExportHistory.record(
            kind = ExportKind.EDITED_BOOK,
            name = "Novel (edited).epub",
            detail = "12 chapter(s)",
            destinationLabel = "Novel (edited).epub",
            destinationUri = "content://docs/novel.epub",
            audiobookId = null,
            outcome = ExportOutcome.DONE,
            errorMessage = null,
            fileName = "Novel (edited).epub",
            runId = "epub_export_1",
            isFolderDestination = false
        )
        (1..12).forEach { i ->
            SessionExportHistory.record(
                kind = ExportKind.AUDIOBOOK,
                name = "Filler $i",
                detail = "1 chapter",
                destinationLabel = "Out",
                destinationUri = "content://tree/$i",
                audiobookId = null,
                outcome = ExportOutcome.DONE,
                errorMessage = null,
                runId = "filler_$i",
                isFolderDestination = true
            )
        }
        runCurrent()

        // History cap stays bounded at MAX_ENTRIES, active task is NOT evicted!
        assertEquals(SessionExportHistory.MAX_ENTRIES, SessionExportHistory.entries.value.size)
        val active = observer.activeTasks.value.single()
        assertEquals(ActiveExportPhase.VALIDATING, active.phase)
        assertTrue(active.canCancelValidation)
        assertFalse(active.canCancel)

        // Duplicate record with same runId is ignored.
        SessionExportHistory.clear()
        val first = SessionExportHistory.record(
            kind = ExportKind.EDITED_BOOK,
            name = "Novel (edited).epub",
            detail = "12 chapter(s)",
            destinationLabel = "Novel (edited).epub",
            destinationUri = "content://docs/novel.epub",
            audiobookId = null,
            outcome = ExportOutcome.DONE,
            errorMessage = null,
            fileName = "Novel (edited).epub",
            runId = "epub_export_9",
            isFolderDestination = false
        )
        val dup = SessionExportHistory.record(
            kind = ExportKind.EDITED_BOOK,
            name = "Novel (edited).epub",
            detail = "12 chapter(s)",
            destinationLabel = "Novel (edited).epub",
            destinationUri = "content://docs/novel.epub",
            audiobookId = null,
            outcome = ExportOutcome.DONE,
            errorMessage = null,
            fileName = "Novel (edited).epub",
            runId = "epub_export_9",
            isFolderDestination = false
        )
        assertEquals(first.id, dup.id)
        assertEquals(1, SessionExportHistory.entries.value.size)

        // Validation cancelled updates note without adding a duplicate row or marking write failed.
        epubFlow.value = EditedBookExportUiState.CancelledValidation(
            taskId = "epub_export_9",
            bookId = 1L,
            bookTitle = "Novel",
            destinationUriString = "content://docs/novel.epub",
            destinationName = "Novel (edited).epub",
            processedChapters = 12
        )
        runCurrent()
        assertTrue(observer.activeTasks.value.isEmpty())
        assertEquals(1, SessionExportHistory.entries.value.size)
        assertEquals(ExportOutcome.DONE, SessionExportHistory.entries.value.single().outcome)
        assertEquals("Check cancelled (file saved)", SessionExportHistory.entries.value.single().validationNote)
    }

    @Test
    fun treeVsDocumentClassification_andMimeTypesAreAccurate() {
        assertTrue(isTreeOnlyExportUri("content://com.android.externalstorage.documents/tree/primary%3ABooks"))
        assertFalse(
            isTreeOnlyExportUri(
                "content://com.android.externalstorage.documents/tree/primary%3ABooks/document/primary%3ABooks%2Fout.m4b"
            )
        )

        val epubRec = ExportRecord(
            id = 1L, kind = ExportKind.EDITED_BOOK, name = "A.epub", detail = "",
            destinationLabel = "", destinationUri = "content://docs/1", audiobookId = null,
            outcome = ExportOutcome.DONE, errorMessage = null, timestampMs = 0L,
            fileName = "A.epub", isFolderDestination = false
        )
        val m4bRec = epubRec.copy(
            id = 2L, kind = ExportKind.BUILT_AUDIOBOOK, name = "B.m4b",
            destinationUri = "content://docs/2", fileName = "B.m4b", isFolderDestination = false
        )
        val folderRec = epubRec.copy(
            id = 3L, kind = ExportKind.AUDIOBOOK, name = "C",
            destinationUri = "content://provider/tree/primary%3AAudiobooks",
            fileName = null, isFolderDestination = true
        )

        assertEquals("application/epub+zip", mimeTypeForExportRecord(epubRec))
        assertEquals("audio/mp4", mimeTypeForExportRecord(m4bRec))
        assertEquals("vnd.android.document/directory", mimeTypeForExportRecord(folderRec))
    }
}
