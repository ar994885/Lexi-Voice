package com.example.ui

/**
 * Two immutable prepared-chapter payloads, separate from the current reader document.
 * Writes are made on the ViewModel's Main coroutine; IO readers see an atomic snapshot.
 */
internal class ReaderNeighborCache<K, V> {
    @Volatile private var entries: List<Pair<K, V>> = emptyList()

    fun get(key: K): V? = entries.firstOrNull { it.first == key }?.second

    fun put(key: K, value: V) {
        entries = (entries.filterNot { it.first == key } + (key to value)).takeLast(2)
    }

    fun clear() {
        entries = emptyList()
    }
}
