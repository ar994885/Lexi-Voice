package com.example.ui

/**
 * The two decisions behind "press Play and it does the right thing", pulled out of the Service and
 * the reader screen so they can be tested without a device.
 *
 * Both shipped wrong once and neither had a test: a Service holds state no unit test can reach, and
 * a Compose screen is not unit-testable at all. Plain functions over plain arguments are the only
 * part of that behaviour the suite can hold on to.
 */
internal object TtsResumeRules {

    /**
     * The sentence index to start TTS from.
     *
     * [bookChapterIndex] and [bookSentenceIndex] are the stored reading position; [onScreenChapter]
     * is the chapter actually open. The two disagree whenever the reader changed chapter after the
     * UI's copy of the book row was taken, and resuming on the stored index then started the new
     * chapter part-way through. Only a position that belongs to the open chapter is resumed.
     */
    fun startSentence(bookChapterIndex: Int?, bookSentenceIndex: Int?, onScreenChapter: Int): Int {
        if (bookChapterIndex == null || bookSentenceIndex == null) return 0
        if (bookChapterIndex != onScreenChapter) return 0
        return bookSentenceIndex.coerceAtLeast(0)
    }

    /**
     * The chapter Play should open after the sleep timer parked on a chapter boundary, or null to
     * resume normally.
     *
     * Without this, Play resumed on the chapter's last sentence, replayed it and parked again, so
     * the button looked dead. At the last chapter there is nowhere to go, so it resumes normally
     * rather than doing nothing at all.
     */
    fun nextChapterAfterPark(
        parkedAtBoundary: Boolean,
        currentChapter: Int,
        chapterCount: Int
    ): Int? {
        if (!parkedAtBoundary) return null
        // No current chapter means nothing to continue from. Without this, -1 + 1 lands on 0,
        // which reads as "jump to the first chapter" — a real jump for nonsense input.
        if (currentChapter < 0) return null
        val next = currentChapter + 1
        return if (next in 0 until chapterCount) next else null
    }
}
