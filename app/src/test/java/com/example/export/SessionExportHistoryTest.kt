package com.example.export

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Before
import org.junit.Test

class SessionExportHistoryTest {
    @Before fun reset() = SessionExportHistory.clear()
    @After fun clean() = SessionExportHistory.clear()

    private fun record(n: Int, outcome: ExportOutcome = ExportOutcome.DONE) =
        SessionExportHistory.record(
            kind = ExportKind.AUDIOBOOK, name = "Book $n", detail = "Chapter $n",
            destinationLabel = "Downloads", destinationUri = "content://exports/$n",
            audiobookId = n.toLong(), outcome = outcome,
            errorMessage = if (outcome == ExportOutcome.FAILED) "Storage full" else null
        )

    @Test
    fun historyIsBoundedAndKeepsNewestFirst() {
        val records = (1..14).map { record(it) }
        assertEquals(records.takeLast(10).reversed(), SessionExportHistory.entries.value)
        assertEquals(14, records.map { it.id }.distinct().size)
    }

    @Test
    fun removeOnlyAffectsTheRequestedExportAndClearDoesNotReuseItsId() {
        val first = record(1)
        val second = record(2)
        SessionExportHistory.remove(first.id)
        SessionExportHistory.remove(Long.MAX_VALUE)
        assertEquals(listOf(second), SessionExportHistory.entries.value)
        SessionExportHistory.clear()
        assertEquals(emptyList<ExportRecord>(), SessionExportHistory.entries.value)
        assertNotEquals(second.id, record(3).id)
    }

    @Test
    fun cancelAndFailureStayDistinctAndRetryKeepsTheOriginalConfig() {
        val failed = record(1, ExportOutcome.FAILED)
        val retry: (android.content.Context) -> Unit = { }
        val stopped = SessionExportHistory.record(
            kind = ExportKind.BUILT_AUDIOBOOK, name = "Book 2", detail = "2 chapters",
            destinationLabel = "Downloads", destinationUri = "content://exports/2",
            audiobookId = null, outcome = ExportOutcome.CANCELLED, errorMessage = null,
            onRetry = retry, fileName = "Book 2.m4b"
        )
        assertEquals(listOf(ExportOutcome.CANCELLED, ExportOutcome.FAILED), SessionExportHistory.entries.value.map { it.outcome })
        assertSame(retry, stopped.onRetry)
        assertEquals("Book 2.m4b", stopped.fileName)
        assertNull(stopped.errorMessage)
        assertEquals("Storage full", failed.errorMessage)
    }
}
