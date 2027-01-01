package com.example.ui

import com.example.data.db.BookEntity
import com.example.ui.screens.latestOpenedLibraryBook
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryContinueTest {
    private fun book(id: Long, openedAt: Long) = BookEntity(
        id = id,
        fileKey = "book-$id.epub",
        folderKey = "folder",
        isDirectPath = true,
        title = "Book $id",
        author = "Author",
        lastOpenedAt = openedAt
    )

    @Test
    fun noReadingHistoryDisablesContinue() {
        assertNull(latestOpenedLibraryBook(emptyList()))
        assertNull(latestOpenedLibraryBook(listOf(book(1, 0))))
    }

    @Test
    fun mostRecentlyOpenedBookIsChosenRegardlessOfListOrder() {
        val last = book(2, 1000).copy(
            currentChapterIndex = 8,
            currentSentenceIndex = 27,
            scrollOffset = 307,
            pagedRatio = 0.45f
        )
        val others = listOf(book(3, 999), last, book(1, 0))
        assertEquals(last, latestOpenedLibraryBook(others))
    }

    @Test
    fun hiddenAndAliasHiddenBooksDoNotBecomeTheVisibleShortcut() {
        val lastVisible = book(1, 100)
        assertEquals(lastVisible, latestOpenedLibraryBook(listOf(
            book(2, 300).copy(isHidden = true),
            lastVisible,
            book(3, 200).copy(isAliasHidden = true)
        )))
    }

    @Test
    fun finishedBookStillQualifiesIfItWasOpenedLast() {
        val last = book(2, 1000).copy(isFinished = true)
        assertEquals(last, latestOpenedLibraryBook(listOf(book(1, 200), last)))
    }
}
