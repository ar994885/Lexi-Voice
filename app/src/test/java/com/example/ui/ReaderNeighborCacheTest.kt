package com.example.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReaderNeighborCacheTest {
    private data class Key(val book: Long, val path: String, val chapter: Int, val rules: List<String>)

    @Test fun onlyTwoNeighborsAreKeptAndMatchingKeyReusesPayload() {
        val cache = ReaderNeighborCache<Key, String>()
        val next = Key(1, "book.epub", 5, emptyList())
        val prev = next.copy(chapter = 3)
        cache.put(next, "next")
        cache.put(prev, "previous")
        assertEquals("next", cache.get(next))
        assertEquals("previous", cache.get(prev))
        cache.put(next.copy(chapter = 6), "later")
        assertNull(cache.get(next))
        assertEquals("previous", cache.get(prev))
    }

    @Test fun otherBookPathOrRulesNeverReuseNeighbor() {
        val cache = ReaderNeighborCache<Key, String>()
        val key = Key(1, "one.epub", 4, listOf("old"))
        cache.put(key, "old text")
        assertNull(cache.get(key.copy(book = 2)))
        assertNull(cache.get(key.copy(path = "two.epub")))
        assertNull(cache.get(key.copy(rules = listOf("new"))))
        cache.clear()
        assertNull(cache.get(key))
    }

    @Test fun duplicateKeyReplacesValueWithoutEvictingOtherNeighbor() {
        val cache = ReaderNeighborCache<Int, String>()
        cache.put(1, "old")
        cache.put(2, "other")
        cache.put(1, "new")
        assertEquals("new", cache.get(1))
        assertEquals("other", cache.get(2))
    }
}
