package com.example.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalOrderTest {
    @Test
    fun chapterFilesSortByEveryNumericRunRatherThanFilename() {
        val expected = listOf("Vol 2 - Chapter 2.mp3", "Vol 2 - Chapter 10.mp3", "Vol 10 - Chapter 1.mp3")
        assertEquals(expected, expected.reversed().sortedWith(NaturalOrder))
    }

    @Test
    fun numbersLargerThanLongSortWithoutOverflow() {
        val short = "Chapter 99999999999999999999"
        val long = "Chapter 100000000000000000000"
        assertEquals(listOf(short, long), listOf(long, short).sortedWith(NaturalOrder))
    }

    @Test
    fun caseAndPaddingTiesKeepImportOrder() {
        val names = listOf("Chapter 010", "chapter 002", "CHAPTER 2", "Chapter 1")
        assertEquals(listOf("Chapter 1", "chapter 002", "CHAPTER 2", "Chapter 010"), names.sortedWith(NaturalOrder))
    }

    @Test
    fun sortingIsAntisymmetricAndTransitiveForMixedLibraryNames() {
        val titles = listOf("", "Book", "Book 0", "Book 00", "book 2", "BOOK 10", "Book A", "Novel 1-2", "Novel 1-10")
        for (a in titles) for (b in titles) {
            val ab = NaturalOrder.compare(a, b).compareTo(0)
            assertEquals(ab, -NaturalOrder.compare(b, a).compareTo(0))
            for (c in titles) if (ab <= 0 && NaturalOrder.compare(b, c) <= 0) {
                assertTrue("$a <= $b <= $c", NaturalOrder.compare(a, c) <= 0)
            }
        }
    }
}
