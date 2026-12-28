package com.example.export

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class EditedBookExportCoordinatorTest {

    @Test
    fun metadataDiff_coversAllTwelveFields_andPreservesKnownVsUnknownOriginals() {
        val diffs = buildEditedMetadataDiff(
            bookTitle = "Old Title",
            bookAuthor = "Old Author",
            bookLanguage = "en",
            title = "New Title",
            subtitle = "A Subtitle",
            author = "New Author",
            language = "fr",
            series = "Chronicles",
            seriesIndex = "2",
            publisher = "Press",
            date = "2026-01-01",
            identifier = "urn:isbn:123",
            rights = "CC-BY",
            subjects = listOf("Fantasy", "Adventure", "Fantasy"),
            synopsis = "A long synopsis describing the whole novel."
        )

        assertEquals(12, diffs.size)
        val byLabel = diffs.associateBy { it.label }

        assertEquals("Old Title", byLabel["Title"]?.originalValue)
        assertEquals("New Title", byLabel["Title"]?.newValue)
        assertEquals("Old Author", byLabel["Author"]?.originalValue)
        assertEquals("fr", byLabel["Language"]?.newValue)
        assertEquals("en", byLabel["Language"]?.originalValue)

        // Unknown originals stay null rather than fabricating empty originals.
        val unknownLabels = listOf(
            "Subtitle", "Series", "Series index", "Publisher",
            "Date", "Identifier", "Rights", "Subjects", "Synopsis"
        )
        unknownLabels.forEach { label ->
            assertNotNull("Expected diff for $label", byLabel[label])
            assertNull("Expected null original for $label", byLabel[label]?.originalValue)
        }

        assertEquals("2", byLabel["Series index"]?.newValue)
        assertEquals("Fantasy, Adventure", byLabel["Subjects"]?.newValue)
        assertTrue(byLabel["Subjects"]?.isExpandable == true)
        assertTrue(byLabel["Synopsis"]?.isExpandable == true)
    }

    @Test
    fun metadataDiff_omitsBlankAndUnchangedFields() {
        val diffs = buildEditedMetadataDiff(
            bookTitle = "Same Title",
            bookAuthor = "Same Author",
            bookLanguage = "en",
            title = "Same Title",
            subtitle = "   ",
            author = "",
            language = "en",
            series = "",
            seriesIndex = "",
            publisher = "",
            date = "",
            identifier = "",
            rights = "",
            subjects = listOf("  "),
            synopsis = ""
        )
        assertTrue(diffs.isEmpty())
    }

    @Test
    fun sameDocumentGuard_detectsUriPathAndDocumentIdMatches() {
        assertTrue(
            isSameDocumentDestination(
                sourceFileKey = "content://provider/doc/1",
                isDirectPath = false,
                destinationUriString = "content://provider/doc/1"
            )
        )
        assertTrue(
            isSameDocumentDestination(
                sourceFileKey = "/storage/emulated/0/Books/demo.epub",
                isDirectPath = true,
                destinationUriString = "file:///storage/emulated/0/Books/demo.epub"
            )
        )
        assertTrue(
            isSameDocumentDestination(
                sourceFileKey = "content://com.android.externalstorage.documents/tree/primary/document/primary%3ABooks%2Fdemo.epub",
                isDirectPath = false,
                destinationUriString = "content://com.android.externalstorage.documents/document/primary%3ABooks%2Fdemo.epub",
                sourceAuthority = "com.android.externalstorage.documents",
                sourceDocId = "primary:Books/demo.epub",
                destAuthority = "com.android.externalstorage.documents",
                destDocId = "primary:Books/demo.epub"
            )
        )
        assertFalse(
            isSameDocumentDestination(
                sourceFileKey = "/storage/emulated/0/Books/demo.epub",
                isDirectPath = true,
                destinationUriString = "/storage/emulated/0/Books/demo (edited).epub"
            )
        )
        assertFalse(
            isSameDocumentDestination(
                sourceFileKey = "content://provider/doc/1",
                isDirectPath = false,
                destinationUriString = "content://provider/doc/2",
                sourceAuthority = "provider",
                sourceDocId = "doc/1",
                destAuthority = "provider",
                destDocId = "doc/2"
            )
        )
    }

    @Test
    fun validationClassifier_distinguishesNullTimeoutFailureAndReport() {
        val nullOutcome = EditedValidationClassifier.classifyOfficialResult(null)
        assertTrue(nullOutcome is EditedValidationOutcome.Failed)

        val timeoutOutcome = EditedValidationClassifier.classifyOfficialResult(
            EpubCheckRunner.Result(false, "", emptyList(), "EPUBCheck timed out")
        )
        assertTrue(timeoutOutcome is EditedValidationOutcome.TimedOut)

        val startFailure = EditedValidationClassifier.classifyOfficialResult(
            EpubCheckRunner.Result(false, "", emptyList(), "EPUBCheck failed to start: boom")
        )
        assertTrue(startFailure is EditedValidationOutcome.Failed)
        assertEquals("EPUBCheck failed to start: boom", (startFailure as EditedValidationOutcome.Failed).message)

        val validResult = EpubCheckRunner.Result(
            valid = false,
            engineVersion = "5.4.0",
            messages = listOf(
                EpubCheckRunner.Message("ERROR", "RSC-005", "Error detail"),
                EpubCheckRunner.Message("WARNING", "OPF-003", "Warning detail")
            ),
            failure = null
        )
        val checked = EditedValidationClassifier.classifyOfficialResult(validResult)
        assertTrue(checked is EditedValidationOutcome.Checked)
        val report = (checked as EditedValidationOutcome.Checked).report
        assertEquals("EPUBCheck 5.4.0", report.engine)
        assertEquals(1, report.errors.size)
        assertEquals(1, report.warnings.size)
    }

    @Test
    fun coordinator_preventsDuplicateLaunch_forSameAndDifferentBook() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val history = mutableListOf<EditedExportHistoryEvent>()
        val coordinator = EditedBookExportCoordinator(scope, recordHistory = { history += it })

        val writeGate = CompletableDeferred<EpubExportResult>()
        val taskA = coordinator.tryStartExport(
            bookId = 1L,
            bookTitle = "Book A",
            sourceFileKey = "content://src/a",
            isDirectPath = false,
            applyRules = true,
            metadata = EpubMetadataOverride(),
            destinationUriString = "content://dst/a",
            destinationName = "Book A (edited).epub",
            checkMode = EditedEpubCheckMode.SKIP,
            exportFn = { _, onProgress ->
                onProgress(1, 3)
                writeGate.await()
            },
            validateBuiltInFn = { EpubValidationReport(emptyList(), emptyList(), 0) },
            validateOfficialFn = { null },
            isOfficialAvailableFn = { false }
        )
        assertNotNull(taskA)
        runCurrent()

        // Same book refused while Writing.
        val dupSame = coordinator.tryStartExport(
            bookId = 1L,
            bookTitle = "Book A",
            sourceFileKey = "content://src/a",
            isDirectPath = false,
            applyRules = true,
            metadata = EpubMetadataOverride(),
            destinationUriString = "content://dst/a2",
            destinationName = "Book A (2).epub",
            checkMode = EditedEpubCheckMode.SKIP,
            exportFn = { _, _ -> EpubExportResult(true, 1, 1) },
            validateBuiltInFn = { EpubValidationReport(emptyList(), emptyList(), 0) },
            validateOfficialFn = { null },
            isOfficialAvailableFn = { false }
        )
        assertNull(dupSame)

        // Different book refused while Writing.
        val dupOther = coordinator.tryStartExport(
            bookId = 2L,
            bookTitle = "Book B",
            sourceFileKey = "content://src/b",
            isDirectPath = false,
            applyRules = true,
            metadata = EpubMetadataOverride(),
            destinationUriString = "content://dst/b",
            destinationName = "Book B (edited).epub",
            checkMode = EditedEpubCheckMode.SKIP,
            exportFn = { _, _ -> EpubExportResult(true, 1, 1) },
            validateBuiltInFn = { EpubValidationReport(emptyList(), emptyList(), 0) },
            validateOfficialFn = { null },
            isOfficialAvailableFn = { false }
        )
        assertNull(dupOther)

        val writing = coordinator.state.value as EditedBookExportUiState.Writing
        assertEquals(1L, writing.bookId)
        assertEquals("Book A", writing.bookTitle)
        assertEquals(1, writing.processed)
        assertEquals(3, writing.total)

        writeGate.complete(EpubExportResult(true, 3, 3))
        runCurrent()

        val completed = coordinator.state.value as EditedBookExportUiState.Completed
        assertEquals(taskA, completed.taskId)
        assertTrue(completed.validation is EditedValidationOutcome.Skipped)
        assertEquals(1, history.size)
        assertEquals(ExportOutcome.DONE, history.single().outcome)
        assertEquals("content://dst/a", history.single().destinationUri)
    }

    @Test
    fun coordinator_recordsWriteFailureOnce_withoutFakeFileReference() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val history = mutableListOf<EditedExportHistoryEvent>()
        val coordinator = EditedBookExportCoordinator(scope, recordHistory = { history += it })

        val taskId = coordinator.tryStartExport(
            bookId = 10L,
            bookTitle = "Broken Copy",
            sourceFileKey = "content://src/10",
            isDirectPath = false,
            applyRules = false,
            metadata = EpubMetadataOverride(),
            destinationUriString = "content://dst/10",
            destinationName = "Broken Copy (edited).epub",
            checkMode = EditedEpubCheckMode.BUILTIN,
            exportFn = { _, _ -> EpubExportResult(false, errorMessage = "Permission revoked") },
            validateBuiltInFn = { throw AssertionError("Must not validate after write failure") },
            validateOfficialFn = { throw AssertionError("Must not validate after write failure") },
            isOfficialAvailableFn = { false }
        )
        assertNotNull(taskId)
        runCurrent()

        val failed = coordinator.state.value as EditedBookExportUiState.Failed
        assertEquals("Permission revoked", failed.errorMessage)
        assertEquals(1, history.size)
        assertEquals(ExportOutcome.FAILED, history.single().outcome)
        assertNull(history.single().destinationUri)
        assertNull(history.single().fileName)
    }

    @Test
    fun coordinator_cancelValidation_preservesSavedFile_ignoresStaleResult_andRunsBuiltInWithoutReexport() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val history = mutableListOf<EditedExportHistoryEvent>()
        var exportCalls = 0
        val validationGate = CompletableDeferred<EpubCheckRunner.Result?>()
        val coordinator = EditedBookExportCoordinator(
            scope = scope,
            recordHistory = { history += it },
            tickIntervalMs = 1_000L
        )

        val taskId = coordinator.tryStartExport(
            bookId = 5L,
            bookTitle = "Big Novel",
            sourceFileKey = "content://src/5",
            isDirectPath = false,
            applyRules = true,
            metadata = EpubMetadataOverride(),
            destinationUriString = "content://dst/5",
            destinationName = "Big Novel (edited).epub",
            checkMode = EditedEpubCheckMode.OFFICIAL,
            exportFn = { _, _ ->
                exportCalls++
                EpubExportResult(true, 120, 125)
            },
            validateBuiltInFn = {
                EpubValidationReport(emptyList(), emptyList(), 125, "built-in structural checker")
            },
            validateOfficialFn = { validationGate.await() },
            isOfficialAvailableFn = { true }
        )!!
        runCurrent()

        val validating = coordinator.state.value as EditedBookExportUiState.Validating
        assertEquals(EditedEpubCheckMode.OFFICIAL, validating.checkMode)
        advanceTimeBy(3_000L)
        runCurrent()
        assertEquals(3, (coordinator.state.value as EditedBookExportUiState.Validating).elapsedSeconds)

        // Cancel validation only.
        assertTrue(coordinator.cancelValidation(taskId))
        runCurrent()

        val cancelled = coordinator.state.value as EditedBookExportUiState.CancelledValidation
        assertEquals("content://dst/5", cancelled.destinationUriString)
        assertEquals(120, cancelled.processedChapters)

        // Simulate EpubCheckRunner swallowing cancellation and returning a stale failure.
        validationGate.complete(EpubCheckRunner.Result(false, "", emptyList(), "EPUBCheck failed to start: cancelled"))
        runCurrent()
        assertTrue(coordinator.state.value is EditedBookExportUiState.CancelledValidation)

        // Wrong taskId cannot acknowledge/clear this result.
        assertFalse(coordinator.acknowledgeResult("wrong_task_id"))
        assertTrue(coordinator.state.value is EditedBookExportUiState.CancelledValidation)

        // Running built-in check inspects the saved file without re-exporting.
        assertTrue(
            coordinator.runBuiltInCheckOnSavedCopy(taskId) {
                EpubValidationReport(emptyList(), emptyList(), 125, "built-in structural checker")
            }
        )
        runCurrent()

        val completed = coordinator.state.value as EditedBookExportUiState.Completed
        assertEquals(1, exportCalls)
        assertEquals(1, history.size)
        assertEquals(ExportOutcome.DONE, history.single().outcome)
        assertTrue(completed.validation is EditedValidationOutcome.Checked)
        val checked = completed.validation as EditedValidationOutcome.Checked
        assertEquals(125, checked.report.checkedEntries)
    }

    @Test
    fun coordinator_keepUnchecked_andOfficialUnavailable_andLargeReportNotTruncated() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val scope = TestScope(dispatcher)
        val coordinator = EditedBookExportCoordinator(scope, recordHistory = {})

        // Official unavailable -> Completed(Skipped) without calling official validator.
        val t1 = coordinator.tryStartExport(
            bookId = 7L,
            bookTitle = "Book 7",
            sourceFileKey = "content://src/7",
            isDirectPath = false,
            applyRules = false,
            metadata = EpubMetadataOverride(),
            destinationUriString = "content://dst/7",
            destinationName = "Book 7.epub",
            checkMode = EditedEpubCheckMode.OFFICIAL,
            exportFn = { _, _ -> EpubExportResult(true, 10, 10) },
            validateBuiltInFn = { EpubValidationReport(emptyList(), emptyList(), 10) },
            validateOfficialFn = { throw AssertionError("Should not invoke unavailable official checker") },
            isOfficialAvailableFn = { false }
        )!!
        runCurrent()
        val s1 = coordinator.state.value as EditedBookExportUiState.Completed
        assertTrue(s1.validation is EditedValidationOutcome.Skipped)
        assertTrue(coordinator.acknowledgeResult(t1))
        assertEquals(EditedBookExportUiState.Idle, coordinator.state.value)

        // Large report (>5 errors and >3 warnings) preserves every entry without truncation.
        val twelveErrors = (1..12).map { EpubIssue(EpubIssue.Severity.ERROR, "Error $it") }
        val eightWarnings = (1..8).map { EpubIssue(EpubIssue.Severity.WARNING, "Warning $it") }
        val t2 = coordinator.tryStartExport(
            bookId = 8L,
            bookTitle = "Book 8",
            sourceFileKey = "content://src/8",
            isDirectPath = false,
            applyRules = false,
            metadata = EpubMetadataOverride(),
            destinationUriString = "content://dst/8",
            destinationName = "Book 8.epub",
            checkMode = EditedEpubCheckMode.BUILTIN,
            exportFn = { _, _ -> EpubExportResult(true, 20, 20) },
            validateBuiltInFn = {
                EpubValidationReport(twelveErrors, eightWarnings, 25, "built-in structural checker")
            },
            validateOfficialFn = { null },
            isOfficialAvailableFn = { false }
        )!!
        runCurrent()
        val s2 = coordinator.state.value as EditedBookExportUiState.Completed
        val checked = s2.validation as EditedValidationOutcome.Checked
        assertEquals(12, checked.report.errors.size)
        assertEquals(8, checked.report.warnings.size)
        assertEquals("Error 12", checked.report.errors.last().message)
        assertEquals("Warning 8", checked.report.warnings.last().message)
        assertTrue(coordinator.acknowledgeResult(t2))

        // Official timeout preserves saved copy and allows keepUnchecked without re-export.
        var exports = 0
        val t3 = coordinator.tryStartExport(
            bookId = 9L,
            bookTitle = "Book 9",
            sourceFileKey = "content://src/9",
            isDirectPath = false,
            applyRules = false,
            metadata = EpubMetadataOverride(),
            destinationUriString = "content://dst/9",
            destinationName = "Book 9.epub",
            checkMode = EditedEpubCheckMode.OFFICIAL,
            exportFn = { _, _ ->
                exports++
                EpubExportResult(true, 50, 50)
            },
            validateBuiltInFn = { EpubValidationReport(emptyList(), emptyList(), 50) },
            validateOfficialFn = { EpubCheckRunner.Result(false, "", emptyList(), "EPUBCheck timed out") },
            isOfficialAvailableFn = { true }
        )!!
        runCurrent()
        val s3 = coordinator.state.value as EditedBookExportUiState.Completed
        assertTrue(s3.validation is EditedValidationOutcome.TimedOut)
        assertTrue(coordinator.keepUnchecked(t3))
        val afterKeep = coordinator.state.value as EditedBookExportUiState.Completed
        assertTrue(afterKeep.validation is EditedValidationOutcome.Skipped)
        assertEquals(1, exports)
    }
}
