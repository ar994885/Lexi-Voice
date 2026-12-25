package com.example.audiobook

/**
 * Unions several sync maps that describe different chapter ranges of the same book.
 *
 * Why this exists: the scan only ever read a file named exactly `sync_map.json`, so
 * when a folder ended up with `sync_map (1).json`, `sync_map_2.json` and so on —
 * which is what Android's file manager produces when the same name is copied twice,
 * and what happens whenever recordings made on one device are moved to another —
 * every chapter outside the first file was invisible and sync silently stopped.
 *
 * Chapters are keyed by `chapterIndex` **and file name**, so maps covering different
 * ranges simply concatenate. The file name is part of the key because one EPUB chapter
 * can be several audio files: since chapters are merged, every fragment of a split
 * chapter shares its chapter's index, and keying by index alone dropped every fragment
 * after the first — read-along then stopped half-way through the chapter. Where two maps
 * describe the *same* file, the entry with more sentences wins, because that is the more
 * complete recording; a tie keeps the first. Book-level metadata is taken from the last
 * map that supplies a non-blank value, so the most recent export wins.
 *
 * Pure Kotlin with no Android dependencies, so it is directly unit-testable.
 */
object SyncMapMerger {

    fun merge(maps: List<BookSyncMap>): BookSyncMap? {
        if (maps.isEmpty()) return null

        // Renumber each map into the book's chapters BEFORE merging. Two volumes both start
        // at their own chapter 0, so merging them as they are collides chapter 0 with
        // chapter 0; and carrying one map's offset onto the merged result moves every other
        // volume's chapters to where the first volume's belong.
        val normalized = maps.map { MapIndexConversion.toBookSpace(it) }

        val byChapterAndFile = LinkedHashMap<Pair<Int, String>, SyncMapChapterEntry>()
        for (map in normalized) {
            for (chapter in map.chapters) {
                val key = chapter.chapterIndex to chapter.fileName
                val existing = byChapterAndFile[key]
                if (existing == null || chapter.sentences.size > existing.sentences.size) {
                    byChapterAndFile[key] = chapter
                }
            }
        }
        if (byChapterAndFile.isEmpty()) return null

        fun lastNonBlank(select: (BookSyncMap) -> String): String =
            maps.asReversed().firstNotNullOfOrNull { select(it).takeIf(String::isNotBlank) } ?: ""

        return BookSyncMap(
            bookTitle = lastNonBlank { it.bookTitle },
            author = lastNonBlank { it.author },
            narrator = lastNonBlank { it.narrator },
            year = lastNonBlank { it.year },
            genre = lastNonBlank { it.genre },
            coverPath = maps.asReversed().firstNotNullOfOrNull { it.coverPath },
            sourceEpubKey = maps.asReversed().firstNotNullOfOrNull { it.sourceEpubKey },
            sourceEpubIsDirect = maps.any { it.sourceEpubIsDirect },
            // No offset on the result: the chapters are already book numbers, so the merged map
            // is whole-book by construction and a second shift would move them again.
            // Stable sort: the several files of one merged chapter keep the order the maps
            // listed them in, which is the order they play in.
            chapters = byChapterAndFile.values.sortedBy { it.chapterIndex }
        )
    }

    /**
     * True when [consolidated] already covers exactly the chapters in [merged], in
     * which case there is nothing to rewrite and the folder can be left alone.
     */
    fun isUpToDate(consolidated: BookSyncMap?, merged: BookSyncMap): Boolean {
        if (consolidated == null) return false
        if (consolidated.chapters.size != merged.chapters.size) return false
        val keys = merged.chapters.map { it.chapterIndex to it.fileName }
        if (consolidated.chapters.map { it.chapterIndex to it.fileName } != keys) {
            return false
        }
        // Sentence counts count too. A richer sibling map can add sentences to a
        // chapter that is already present, and comparing only the chapter set left
        // the consolidated file on disk permanently behind what playback used.
        val onDisk = consolidated.chapters.associate {
            (it.chapterIndex to it.fileName) to it.sentences.size
        }
        return merged.chapters.all { onDisk[it.chapterIndex to it.fileName] == it.sentences.size }
    }
}
