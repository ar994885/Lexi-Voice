package com.example.audiobook

/**
 * Which volume of a multi-volume book the reader should open, and when a volume counts as
 * finished.
 *
 * A book can have several audiobooks linked to it — one per volume — and each one knows the
 * book chapter it starts at ([com.example.data.db.AudiobookEntity.chapterOffset]). Before this,
 * the reader took the first match, so a book open at chapter 103 could open the audiobook that
 * starts at chapter 1. The rules are here rather than in the screens so they can be tested:
 * a composable is not testable in this project and a Service is not unit-testable.
 */
object VolumeProgressRules {

    /** How close to the end counts as the end: the last two seconds of the volume. */
    const val END_TOLERANCE_MS = 2_000L

    /**
     * How far back from the end reopens a finished volume. Wider than [END_TOLERANCE_MS] so a
     * one-second scrub at the end does not flip the badge on and off.
     */
    const val REOPEN_TOLERANCE_MS = 10_000L

    /** The parts of an audiobook row these rules need. */
    data class VolumeRef(
        val id: Long,
        val chapterOffset: Int,
        val chapterCount: Int,
        val lastPlayedAt: Long,
        val isFinished: Boolean
    ) {
        /** Last book chapter this volume covers, inclusive. */
        val lastChapter: Int
            get() = chapterOffset + chapterCount.coerceAtLeast(1) - 1

        fun covers(bookChapterIndex: Int): Boolean =
            bookChapterIndex >= chapterOffset && bookChapterIndex <= lastChapter
    }

    /**
     * The volume that holds [bookChapterIndex], or the one played most recently when none does.
     *
     * "None does" is the normal case for a book whose audiobook is the whole novel, and for a
     * volume map that starts at 0 while the book is at chapter 300.
     */
    fun activeVolume(volumes: List<VolumeRef>, bookChapterIndex: Int): VolumeRef? {
        if (volumes.isEmpty()) return null
        val covering = volumes.filter { it.covers(bookChapterIndex) }
        val pool = covering.ifEmpty { volumes }
        return pool.maxWithOrNull(
            compareBy<VolumeRef> { it.lastPlayedAt }.thenBy { -it.chapterOffset }
        )
    }

    /** True when [positionMs] is at the end of a volume that has a length. */
    fun isAtEnd(positionMs: Long, durationMs: Long): Boolean =
        durationMs > 0L && positionMs >= durationMs - END_TOLERANCE_MS

    /**
     * The finished flag after a position is written.
     *
     * Reaching the end sets it; going back more than [REOPEN_TOLERANCE_MS] clears it, because
     * listening again is not the same as having finished. In between, the flag keeps whatever
     * it was, so a seek to 98% does not silently reopen a finished volume.
     */
    fun finishedAfter(wasFinished: Boolean, positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0L) return wasFinished
        return when {
            isAtEnd(positionMs, durationMs) -> true
            positionMs <= durationMs - REOPEN_TOLERANCE_MS -> false
            else -> wasFinished
        }
    }

    /** The book chapter a switch to [volume] would move the reading position to. */
    fun switchTargetChapter(volume: VolumeRef): Int = volume.chapterOffset
}
