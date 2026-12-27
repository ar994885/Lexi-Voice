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

    private fun sampleAudioConfig(
        title: String = "Book One",
        runId: String = "run_1",
        chapterIndices: List<Int> = listOf(0, 1, 2, 3)
    ) = ExportBatchConfig(
        sourceTitle = title,
        bookFileKey = "content://book/1",
        isDirectPath = false,
        coverPath = null,
        outputTreeUri = "content://tree/primary%3AAudiobooks",
        outputFolderName = "Audiobooks",
        chapters = chapterIndices.map { idx ->
            ExportChapterRequest(idx, "Chapter ${idx + 1}", "Chapter ${idx + 1}", "ch$idx.xhtml", wordCount = 100, estimatedMinutes = 1)
        },
        m4aMetadata = M4aMetadataConfig(),
        enginePackage = "com.example.tts",
        voiceName = "en-us",
        localeTag = "en-US",
        runId = runId
    )

    @Test
    fun audioLifecycle_tracksGeneratingPausedResumeAccurateCountsAndSingleTerminalRecord() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val audioFlow = MutableStateFlow(ExportProgressState(isCompleted = true)) // Already terminal at startup -> ignored
        val epubFlow = MutableStateFlow<EditedBookExportUiState>(EditedBookExportUiState.Idle)
        var currentConfig: ExportBatchConfig? = sampleAudioConfig(runId = "run_alpha", chapterIndices = listOf(1, 6, 7, 8, 49))

        val observer = SessionExportObserver(
            scope = scope,
            audioStateFlow = audioFlow,
            epubStateFlow = epubFlow,
            audioConfigProvider = { currentConfig }
        )
        observer.start()
        observer.start() // Idempotent: second call must not register a duplicate collector.
        runCurrent()
        assertTrue(SessionExportHistory.entries.value.isEmpty())
        assertTrue(observer.activeTasks.value.isEmpty())

        // Start running
        audioFlow.value = ExportProgressState(
            runId = "run_alpha",
            isRunning = true,
            currentChapterNumber = 1,
            totalChapters = 5,
            requestedChaptersCount = 5,
            currentChapterTitle = "Chapter 2",
            batchProgressPercent = 20,
            outputFolderName = "Book One"
        )
        runCurrent()
        val running = observer.activeTasks.value.single()
        assertEquals(ActiveExportPhase.GENERATING, running.phase)
        assertTrue(running.canPause)
        assertFalse(running.canResume)
        assertTrue(running.canCancel)
        assertEquals(20, running.progressPercent)

        // Pause
        audioFlow.value = audioFlow.value.copy(isPaused = true)
        runCurrent()
        val paused = observer.activeTasks.value.single()
        assertEquals(ActiveExportPhase.PAUSED, paused.phase)
        assertFalse(paused.canPause)
        assertTrue(paused.canResume)

        // Resume + config overwritten externally before completion (observer keeps start snapshot)
        currentConfig = sampleAudioConfig("Unrelated Later Book", runId = "run_other")
        audioFlow.value = audioFlow.value.copy(isPaused = false, batchProgressPercent = 80)
        runCurrent()
        assertEquals(ActiveExportPhase.GENERATING, observer.activeTasks.value.single().phase)

        // Stale terminal callback from a mismatched runId must be ignored.
        audioFlow.value = ExportProgressState(
            runId = "stale_run_id",
            isRunning = false,
            isCompleted = true,
            savedChaptersCount = 1,
            requestedChaptersCount = 1,
            outputFolderName = "Wrong Folder"
        )
        runCurrent()
        assertTrue(SessionExportHistory.entries.value.isEmpty())
        assertEquals(1, observer.activeTasks.value.size)

        // Real completion with actual child folder URI & savedArtifactUris + repeated emission produces one record.
        val artifacts = listOf(
            "content://tree/doc/ch2.mp3",
            "content://tree/doc/ch7.mp3",
            "content://tree/doc/ch8.mp3",
            "content://tree/doc/ch9.mp3",
            "content://tree/doc/ch50.mp3"
        )
        audioFlow.value = ExportProgressState(
            runId = "run_alpha",
            isRunning = false,
            isCompleted = true,
            savedChaptersCount = 5,
            requestedChaptersCount = 5,
            exportedFilesCount = 5,
            outputFolderName = "Book One",
            outputFolderUri = "content://tree/doc/Book%20One",
            isFolderDestination = true,
            savedArtifactUris = artifacts
        )
        runCurrent()
        audioFlow.value = audioFlow.value.copy(batchProgressPercent = 100)
        runCurrent()

        assertTrue(observer.activeTasks.value.isEmpty())
        val entries = SessionExportHistory.entries.value
        assertEquals(1, entries.size)
        val rec = entries.single()
        assertEquals("Book One", rec.name)
        assertEquals(ExportOutcome.DONE, rec.outcome)
        assertEquals("5 chapters saved", rec.detail)
        assertEquals("content://tree/doc/Book%20One", rec.destinationUri)
        assertEquals(artifacts, rec.savedArtifactUris)
        assertNull(rec.audiobookId)
        assertNull(rec.fileName)
        assertTrue(rec.isFolderDestination == true)
    }

    @Test
    fun formatSavedChaptersDetail_handlesNonContiguousPartialAndFullCounts() {
        assertEquals("5 chapters saved", formatSavedChaptersDetail(5, 5))
        assertEquals("2 of 5 chapters saved", formatSavedChaptersDetail(2, 5))
        assertEquals("1 chapter saved", formatSavedChaptersDetail(1, 1))
        assertEquals("0 of 3 chapters saved", formatSavedChaptersDetail(0, 3))
        assertEquals("0 chapters saved", formatSavedChaptersDetail(0, 0))
    }

    @Test
    fun epubObserver_updatesValidationNoteWithoutDuplicate_andActiveTaskSurvivesHistoryCap() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val audioFlow = MutableStateFlow(ExportProgressState())
        val epubFlow = MutableStateFlow<EditedBookExportUiState>(EditedBookExportUiState.Idle)

        val observer = SessionExportObserver(
            scope = scope,
            audioStateFlow = audioFlow,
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
