package com.example.tts

/**
 * Local position for the queued TTS transport, independent of the submission cursor.
 * A deliberate seek (including a chapter skip while paused) replaces both positions.
 * Only an accepted onStart callback can make a sentence audible again.
 */
internal class QueuedResumePosition {
    var audibleIndex: Int = -1
        private set
    var resumeIndex: Int = -1
        private set

    fun reposition(sentenceIndex: Int) {
        audibleIndex = -1
        resumeIndex = sentenceIndex
    }

    fun started(sentenceIndex: Int) {
        audibleIndex = sentenceIndex
        resumeIndex = sentenceIndex
    }

    fun capturePause(activeIndex: Int?) {
        val audible = activeIndex ?: audibleIndex
        if (audible >= 0) resumeIndex = audible
    }
}
