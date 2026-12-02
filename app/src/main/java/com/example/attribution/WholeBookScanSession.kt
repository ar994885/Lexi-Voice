package com.example.attribution

/**
 * Collects a whole-book scan's evidence and decides when it is safe to commit.
 *
 * This exists for one guarantee: a scan that is cancelled, or that never reached the last
 * chapter, must not produce a plan at all. Everything that writes — cast rows, chapter
 * scripts, the saved record — happens on the far side of [plan], so "cancelled halfway"
 * and "left the previous result alone" are the same statement.
 */
class WholeBookScanSession(private val chaptersTotal: Int) {

    private val evidence = mutableListOf<ChapterCastEvidence>()
    private var cancelled = false

    val isCancelled: Boolean get() = cancelled

    val completedChapters: Int get() = evidence.size

    /** Stops the session. Any later [record] is ignored and [plan] stays null. */
    fun cancel() {
        cancelled = true
    }

    /** Adds one chapter's evidence. Returns false once the session has been cancelled. */
    fun record(chapter: ChapterCastEvidence): Boolean {
        if (cancelled) return false
        evidence.add(chapter)
        return true
    }

    /**
     * The reconciled cast, or null when the scan was cancelled or is missing chapters.
     *
     * Callers must treat null as "write nothing": the previous cast and the previous
     * chapter scripts stay exactly as they are.
     */
    fun plan(
        savedCast: List<CharacterProfile> = emptyList(),
        userOwnedNames: Set<String> = emptySet(),
        ignoredNames: Set<String> = emptySet(),
        trustChapterCoverage: Boolean = true
    ): CastReconciliation? {
        if (cancelled) return null
        if (evidence.size < chaptersTotal) return null
        return CastReconciler.reconcile(
            chapters = evidence,
            savedCast = savedCast,
            userOwnedNames = userOwnedNames,
            ignoredNames = ignoredNames,
            trustChapterCoverage = trustChapterCoverage
        )
    }
}
