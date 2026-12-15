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
     * The sentence the player resumes on when the press reaches it directly — the notification,
     * the headset button, the mini player — rather than through the reader's Play button.
     *
     * [pausedBookId], [pausedChapterIndex] and [pausedSentenceIndex] are what the player recorded
     * when it paused; [loadedBookId] and [loadedChapterIndex] are what the session holds now. The
     * reader pushes a chapter into the session as soon as it opens one, even while the player sits
     * paused, and opening another book does the same, so the two disagree after "pause in Chapter 2,
     * open Chapter 3". The old index then points part-way into text that was never played, which is
     * how Chapter 3 started in the middle. The book is checked as well as the chapter: Chapter 3 of
     * one book must not inherit Chapter 3's position in another.
     */
    fun resumeSentence(
        pausedBookId: Long,
        pausedChapterIndex: Int,
        pausedSentenceIndex: Int,
        loadedBookId: Long,
        loadedChapterIndex: Int
    ): Int {
        if (pausedBookId != loadedBookId) return 0
        if (pausedChapterIndex != loadedChapterIndex) return 0
        return pausedSentenceIndex.coerceAtLeast(0)
    }

    /**
     * True when Play should hand the press to the paused player instead of starting the open
     * chapter from its own position.
     *
     * The reader used to hand the press over whenever the player was active for the same book,
     * whatever chapter it had paused in, so opening Chapter 3 after pausing in Chapter 2 resumed
     * Chapter 2's sentence index inside Chapter 3's text. Only a player paused in the chapter on
     * screen is resumed; a player paused in another book is not this reader's player at all.
     */
    fun resumesPausedPlayer(
        pausedBookId: Long,
        pausedChapterIndex: Int,
        openBookId: Long,
        openChapterIndex: Int
    ): Boolean {
        if (pausedBookId < 0L) return false
        if (pausedBookId != openBookId) return false
        return pausedChapterIndex == openChapterIndex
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
