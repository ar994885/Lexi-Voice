package com.example.audiobook

/**
 * Converts between a sync map's chapter numbering and the EPUB's.
 *
 * A map recorded against one volume starts at 0 because that volume's EPUB started at 0.
 * The book it belongs to here is the whole novel, whose chapters run 99..198 for the second
 * volume. Writing the map's number straight into the book's reading position put the user in
 * chapter 4 of the book while they were listening to chapter 103 of it, and the read-along
 * highlight and "continue where I left off" inherited the same wrong number.
 *
 * The offset is data ([BookSyncMap.chapterOffset]) and it is applied in exactly one place:
 * [toBookSpace], when a map is turned into the timeline the player reads. Nothing downstream
 * needs to know a map was volume-relative, and no call site adjusts a number on its own.
 * Pure functions over plain Ints, so it is directly unit-testable like `TtsResumeRules`.
 */
object MapIndexConversion {

    /** The book chapter this map chapter belongs to. */
    fun chapterToBook(mapChapterIndex: Int, chapterOffset: Int): Int =
        mapChapterIndex + chapterOffset

    /** The map chapter this book chapter came from. */
    fun chapterToMap(bookChapterIndex: Int, chapterOffset: Int): Int =
        bookChapterIndex - chapterOffset

    /**
     * The book sentence this map sentence belongs to.
     *
     * [sentenceOffset] only ever applies to the map's first chapter. It exists for the one
     * case where a chapter is split across two volumes, so the later volume's map starts
     * part-way through it; every chapter after the first starts at its own sentence 0.
     */
    fun sentenceToBook(
        mapChapterIndex: Int,
        mapSentenceIndex: Int,
        chapterOffset: Int,
        sentenceOffset: Int
    ): Int = if (mapChapterIndex == 0) mapSentenceIndex + sentenceOffset else mapSentenceIndex

    /** True when this map already speaks book numbers. */
    fun isIdentity(map: BookSyncMap): Boolean =
        map.chapterOffset == 0 && map.sentenceOffset == 0

    /**
     * The same map, renumbered into the book's chapter space.
     *
     * The returned map carries `chapterOffset = 0`, because the numbers are now book numbers:
     * a second pass must not shift them again.
     */
    fun toBookSpace(map: BookSyncMap): BookSyncMap {
        if (isIdentity(map)) return map
        val chapters = map.chapters.map { chapter ->
            val shiftedSentences = if (chapter.chapterIndex == 0 && map.sentenceOffset != 0) {
                chapter.sentences.map { sentence ->
                    sentence.copy(
                        sentenceIndex = sentenceToBook(
                            mapChapterIndex = chapter.chapterIndex,
                            mapSentenceIndex = sentence.sentenceIndex,
                            chapterOffset = map.chapterOffset,
                            sentenceOffset = map.sentenceOffset
                        )
                    )
                }
            } else {
                chapter.sentences
            }
            chapter.copy(
                chapterIndex = chapterToBook(chapter.chapterIndex, map.chapterOffset),
                sentences = shiftedSentences
            )
        }
        return map.copy(chapters = chapters, chapterOffset = 0, sentenceOffset = 0)
    }
}
