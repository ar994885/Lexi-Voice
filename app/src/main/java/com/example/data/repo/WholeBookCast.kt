package com.example.data.repo

import com.example.attribution.CastCandidate
import com.example.attribution.CastScanRecord
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

/**
 * Progress of one whole-book character scan.
 *
 * Shared by the Library and the reader because a scan can be started from either, it
 * outlives the screen that started it, and both places need to show the same numbers and
 * offer the same Cancel. It is deliberately *not* persisted: what is persisted is the
 * completed record ([CastScanRecord]) and the cast itself, so a killed app shows no
 * half-finished progress bar on the next launch.
 */
data class WholeBookCastState(
    val bookId: Long = -1L,
    val bookTitle: String = "",
    val isRunning: Boolean = false,
    /** "Reading chapters", "Finding characters", "Assigning speakers". */
    val phaseLabel: String = "",
    val chaptersDone: Int = 0,
    val chaptersTotal: Int = 0,
    val charactersFound: Int = 0,
    val candidatesFound: Int = 0,
    /** Set when the last run finished or stopped; cleared when a new one starts. */
    val message: String = "",
    val errorMessage: String = "",
    val completedAt: Long = 0L,
    val wasUpToDate: Boolean = false,
    /** Names found but not promoted, across every chapter of the scan. */
    val candidates: List<CastCandidate> = emptyList()
) {
    /** "Chapter 3 of 12", or a neutral label before the chapter list is known. */
    val progressLabel: String
        get() = if (chaptersTotal > 0) "Chapter $chaptersDone of $chaptersTotal" else "Reading chapters…"

    /** 0f..1f for a determinate bar, or null while the total is still unknown. */
    val fraction: Float?
        get() = if (chaptersTotal > 0) (chaptersDone.toFloat() / chaptersTotal).coerceIn(0f, 1f) else null
}

/** What one whole-book scan did. */
sealed interface WholeBookCastOutcome {
    data class Completed(
        val characters: Int,
        val candidates: Int,
        val chapters: Int,
        /** True when a saved result already matched this content, so nothing was rescanned. */
        val upToDate: Boolean
    ) : WholeBookCastOutcome

    data class Failed(val message: String) : WholeBookCastOutcome

    data object Cancelled : WholeBookCastOutcome
}

/**
 * The single running scan, and the only place its Job lives.
 *
 * The job is launched in the application scope so navigating away does not kill a scan
 * mid-book; keeping the handle here means Cancel works from whichever screen is on top.
 */
object WholeBookCastStateHolder {

    private val _state = MutableStateFlow(WholeBookCastState())
    val state: StateFlow<WholeBookCastState> = _state.asStateFlow()

    private var job: Job? = null

    val isRunning: Boolean get() = job?.isActive == true

    fun attach(job: Job) {
        this.job = job
    }

    fun cancel() {
        job?.cancel()
        job = null
        _state.update {
            it.copy(
                isRunning = false,
                message = "Stopped at chapter ${it.chaptersDone} of ${it.chaptersTotal}. Nothing was marked as analysed.",
                errorMessage = ""
            )
        }
    }

    fun start(bookId: Long, bookTitle: String) {
        _state.value = WholeBookCastState(
            bookId = bookId,
            bookTitle = bookTitle,
            isRunning = true,
            phaseLabel = "Reading chapters",
            message = ""
        )
    }

    /** Moves the bar to a new pass. A whole-book scan is three passes over the same chapters. */
    fun phase(label: String, chaptersTotal: Int) {
        _state.update {
            it.copy(phaseLabel = label, chaptersTotal = chaptersTotal, chaptersDone = 0)
        }
    }

    fun progress(chaptersDone: Int, chaptersTotal: Int, characters: Int, candidates: Int) {
        _state.update {
            it.copy(
                chaptersDone = chaptersDone,
                chaptersTotal = chaptersTotal,
                charactersFound = characters,
                candidatesFound = candidates
            )
        }
    }

    fun completed(bookId: Long, bookTitle: String, record: CastScanRecord) {
        job = null
        _state.value = WholeBookCastState(
            bookId = bookId,
            bookTitle = bookTitle,
            isRunning = false,
            chaptersDone = record.chapterCount,
            chaptersTotal = record.chapterCount,
            charactersFound = record.characterCount,
            candidatesFound = record.candidates.size,
            completedAt = record.completedAt,
            candidates = record.candidates,
            message = "Analysed ${record.chapterCount} chapters · ${record.characterCount} characters."
        )
    }

    /** A saved result already matched this content: report it without touching the book. */
    fun upToDate(bookId: Long, bookTitle: String, record: CastScanRecord) {
        job = null
        _state.value = WholeBookCastState(
            bookId = bookId,
            bookTitle = bookTitle,
            isRunning = false,
            chaptersDone = record.chapterCount,
            chaptersTotal = record.chapterCount,
            charactersFound = record.characterCount,
            completedAt = record.completedAt,
            candidatesFound = record.candidates.size,
            candidates = record.candidates,
            wasUpToDate = true,
            message = "Already analysed · ${record.characterCount} characters. Tap Re-analyse to scan again."
        )
    }

    fun failed(bookId: Long, bookTitle: String, message: String) {
        job = null
        _state.update {
            it.copy(
                bookId = bookId,
                bookTitle = bookTitle,
                isRunning = false,
                errorMessage = message,
                message = ""
            )
        }
    }

    /** The book was deleted or the cast cleared; drop the numbers that describe it. */
    fun clearFor(bookId: Long) {
        if (_state.value.bookId == bookId) {
            job?.cancel()
            job = null
            _state.value = WholeBookCastState()
        }
    }
}
