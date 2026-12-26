package com.example.ui

import com.example.ui.screens.buildLibraryNoMatchBody
import org.junit.Assert.assertEquals
import org.junit.Test

class LibraryEmptyMatchTest {

    @Test
    fun noMatchBody_queryAndMultipleFilters() {
        assertEquals(
            "No books match \"dune\" with 2 active filters.",
            buildLibraryNoMatchBody("  dune  ", 2)
        )
    }

    @Test
    fun noMatchBody_queryAndSingleFilter() {
        assertEquals(
            "No books match \"foundation\" with 1 active filter.",
            buildLibraryNoMatchBody("foundation", 1)
        )
    }

    @Test
    fun noMatchBody_queryOnly() {
        assertEquals(
            "No books match \"hobbit\".",
            buildLibraryNoMatchBody("hobbit", 0)
        )
    }

    @Test
    fun noMatchBody_filtersOnly() {
        assertEquals(
            "No books match the 1 active filter.",
            buildLibraryNoMatchBody("   ", 1)
        )
        assertEquals(
            "No books match the 3 active filters.",
            buildLibraryNoMatchBody("", 3)
        )
    }

    @Test
    fun noMatchBody_neitherFallsBackSafely() {
        assertEquals(
            "Clear a filter to see more books.",
            buildLibraryNoMatchBody("", 0)
        )
    }
}
