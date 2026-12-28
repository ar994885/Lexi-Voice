package com.example.audiobook

/**
 * Turns a hand-placed `sync_map.json` into something the player can actually open.
 *
 * Why this exists: a map is written on whichever device recorded the audio, so the
 * `fileUri` of every chapter names *that* device's path. Moving the folder — or
 * flattening five `.m4b` into one directory, which is what the first real book this
 * feature met had done — leaves every one of those paths dead. A row built straight
 * from the map then looks correct in the library and plays nothing, so the paths are
 * resolved and checked *before* any row is written, and the chapters whose audio is
 * genuinely absent are reported instead of stored.
 *
 * Resolution order per chapter, deliberately narrow:
 *  1. the `fileUri` the map carries, if it is there;
 *  2. otherwise a file with the chapter's own `fileName` inside the imported folder;
 *  3. otherwise a miss, which the caller must show rather than paper over.
 *
 * The chapter index base is taken from the data and never renumbered: a map built
 * against one volume legitimately starts at 0, a whole-series map legitimately starts
 * at 0 and runs to 440. Pure Kotlin with no Android dependencies, so it is directly
 * unit-testable, like [SyncMapMerger] and `TtsResumeRules`.
 */
object FolderSyncMapImport {
    /** One immutable index per selected folder. Preserve all collisions; never choose one arbitrarily. */
    internal class AudioFolderIndex(entries: List<Pair<String, String>>) {
        private val byName = entries.groupBy { it.first.lowercase(java.util.Locale.ROOT) }
            .mapValues { (_, matches) -> matches.map { it.second }.distinct() }
        private val entriesByUri = entries.groupBy { it.second }
        private val uris = entriesByUri.keys

        fun contains(uri: String): Boolean = uri in uris
        fun matchesName(uri: String, name: String): Boolean = name.isBlank() ||
            entriesByUri[uri].orEmpty().any { it.first.equals(name, ignoreCase = true) }

        /** Count distinct audio files, not map chapters (one M4B can span many). */
        fun coverageProblem(chapters: List<SyncMapChapterEntry>): String? {
            val mapped = chapters.mapTo(HashSet()) { it.fileUri }
            val unmapped = (uris - mapped).map { uri -> entriesByUri.getValue(uri).first().first }
            if (unmapped.isEmpty()) return null
            val examples = unmapped.sorted().take(5).joinToString(", ")
            return "The sync map covers ${mapped.size} of ${uris.size} audio files in the selected folder. " +
                "${unmapped.size} audio file(s) have no map entry: $examples" +
                (if (unmapped.size > 5) ", …" else "") +
                ". Nothing was imported. Choose the folder containing only the mapped audio, " +
                "correct the map, or scan the audio without the map."
        }
        fun candidates(fileName: String): List<String> =
            byName[fileName.lowercase(java.util.Locale.ROOT)].orEmpty()
    }


    /**
     * [map] with every chapter's path resolved, plus what it cost to resolve it.
     *
     * [missingPaths] is what the user is shown when a folder cannot be imported; an
     * empty list with a non-empty chapter list is the only state worth writing to the
     * database.
     */
    data class Resolution(
        val map: BookSyncMap,
        val repairedPaths: Int,
        val missingPaths: List<String>,
        /** Names that matched more than one file in the folder, so none was chosen. */
        val ambiguousNames: List<String>,
        val folderUri: String
    ) {
        val isImportable: Boolean
            get() = map.chapters.isNotEmpty() && missingPaths.isEmpty() && ambiguousNames.isEmpty()
    }

    /**
     * Resolves every chapter path in [map].
     *
     * @param fallbackFolderUri used when the chapter paths cannot name a common parent,
     *   which is the case for `content://` URIs.
     * @param exists answers "is the audio at this uri, on this device?" — [isDirectPath]
     *   says whether the uri is a filesystem path or a document uri.
     * @param findByFileName every file in the imported folder with this name. One match is
     *   repaired to; two or more is reported instead of picking the first, because two volumes
     *   of a series both hold a `Vol 1.m4b` and the wrong pick plays the wrong book.
     */
    fun resolve(
        map: BookSyncMap,
        fallbackFolderUri: String,
        exists: (uri: String, isDirectPath: Boolean) -> Boolean,
        findByFileName: (fileName: String) -> List<String>,
        matchesExistingName: (uri: String, fileName: String) -> Boolean = { _, _ -> true }
    ): Resolution {
        var repaired = 0
        val missing = mutableListOf<String>()
        val ambiguous = mutableListOf<String>()

        val chapters = map.chapters.sortedBy { it.chapterIndex }.map { chapter ->
            val uri = chapter.fileUri
            if (uri.isNotBlank() && exists(uri, chapter.isDirectPath) && matchesExistingName(uri, chapter.fileName)) {
                return@map chapter.withDirectPathMatchingUri()
            }
            val name = chapter.fileName
            val candidates = name
                .takeIf { it.isNotBlank() }
                ?.let { wanted -> runCatching { findByFileName(wanted) }.getOrDefault(emptyList()) }
                .orEmpty()
                .distinct()
            when {
                candidates.size == 1 -> {
                    repaired++
                    chapter.copy(fileUri = candidates.single()).withDirectPathMatchingUri()
                }
                // More than one file carries this name: binding to the first one is a guess
                // that plays the wrong book, so nothing is bound and the caller is told.
                candidates.size > 1 -> {
                    ambiguous += name
                    chapter
                }
                else -> {
                    missing += uri.ifBlank { name }
                    chapter
                }
            }
        }

        val parents = chapters.mapNotNull { directParentOf(it.fileUri) }
        return Resolution(
            map = map.copy(chapters = chapters),
            repairedPaths = repaired,
            missingPaths = missing,
            ambiguousNames = ambiguous.distinct(),
            folderUri = commonParentOf(parents) ?: fallbackFolderUri
        )
    }

    /** Validate map-supplied timing before timeline calculation or publication. */
    fun timingProblem(map: BookSyncMap): String? {
        if (map.chapterOffset < 0 || map.sentenceOffset < 0) return "Negative map offset."
        var totalMs = 0L
        for (chapter in map.chapters) {
            chapterTimingProblem(chapter, map.chapterOffset, map.sentenceOffset)?.let { return it }
            // flattenToTimeline's end calculations must not wrap Long, including legacy
            // minimum sentence duration handling near the end of an entry.
            if (chapter.durationMs > Long.MAX_VALUE - 100L - totalMs) return "Audio duration overflows the timeline."
            totalMs += chapter.durationMs
        }
        return null
    }

    /** For scans, retain independent valid entries while treating bad timing as unmapped.
     * The caller must never rewrite the user's malformed map with this filtered copy.
     */
    internal fun usableTimingsForScan(map: BookSyncMap): BookSyncMap? {
        if (map.chapterOffset < 0 || map.sentenceOffset < 0) return null
        val usable = map.copy(chapters = map.chapters.filter {
            chapterTimingProblem(it, map.chapterOffset, map.sentenceOffset) == null
        })
        return usable.takeIf { it.chapters.isNotEmpty() && timingProblem(it) == null }
    }

    internal fun chapterTimingProblem(
        chapter: SyncMapChapterEntry,
        chapterOffset: Int,
        sentenceOffset: Int
    ): String? {
        val label = chapter.fileName.ifBlank { chapter.title }
        if (chapter.durationMs <= 0L) return "Invalid audio duration for $label (${chapter.durationMs} ms)."
        if (chapter.chapterIndex < 0 || chapter.chapterIndex.toLong() + chapterOffset > Int.MAX_VALUE) {
            return "Invalid chapter index for $label."
        }
        for (sentence in chapter.sentences) {
            val shift = if (chapter.chapterIndex == 0) sentenceOffset else 0
            if (sentence.sentenceIndex < 0 || sentence.sentenceIndex.toLong() + shift > Int.MAX_VALUE ||
                sentence.offsetMs < 0L || sentence.endOffsetMs <= sentence.offsetMs ||
                sentence.offsetMs >= chapter.durationMs || sentence.endOffsetMs > chapter.durationMs
            ) return "Invalid sentence timing for $label."
        }
        return null
    }

    /**
     * One playlist entry per audio file, spanning that file's first chapter to its last.
     *
     * Null when the chapters return to a file they already left (`A → B → A`). That order
     * cannot be represented as one range per file: collapsing it would give A a span covering
     * B's chapters, so seeking would land in the wrong place and the timeline would lie. The
     * import refuses such a map rather than playing it wrong.
     */
    fun playlistFilesFor(chapterFiles: List<Mp3ChapterFileMeta>): List<Mp3ChapterFileMeta>? {
        val order = LinkedHashMap<String, Int>()
        val out = mutableListOf<Mp3ChapterFileMeta>()
        var lastUri: String? = null
        for (file in chapterFiles) {
            val at = order[file.fileUri]
            if (at == null) {
                order[file.fileUri] = out.size
                out += file.copy(chapterIndex = out.size)
            } else {
                // A repeat is only legal while it is still the current file.
                if (file.fileUri != lastUri) return null
                val existing = out[at]
                val end = maxOf(existing.endMs, file.endMs)
                out[at] = existing.copy(endMs = end, durationMs = end - existing.startMs)
            }
            lastUri = file.fileUri
        }
        return out
    }

    /**
     * The timing file an import should end up with, or null for none.
     *
     * A map with no sentence timings must leave the audiobook with no timing file. The shared
     * upsert reads a null as "keep the old value", which is right for a field the caller did
     * not touch and wrong here: keeping the previous map's timings points the reader at
     * sentence times for audio that has been replaced. So the answer is computed from this
     * import alone and written explicitly, whether it is a path or a clear.
     */
    fun syncPathAfterImport(hasSentences: Boolean, resolvedPath: String?): String? =
        if (hasSentences) resolvedPath else null

    /**
     * Whether the scan should create a standalone row for one audio file.
     *
     * Two reasons not to: the file already has a row, or a folder audiobook already plays it.
     * The second is what stops a refresh from splitting one book back into N+1 library
     * entries after the user imported the folder as a single audiobook.
     *
     * Nothing is deleted to achieve this. An existing standalone row is left alone even when
     * a folder audiobook also covers its file: an unlinked entry at 0:00 is not proof that
     * the scan made it — a manual import, or a book played and reset to the start, looks the
     * same — so it is kept and the user decides.
     */
    fun shouldCreateStandaloneRow(hasRowForFile: Boolean, coveredByGroup: Boolean): Boolean =
        !hasRowForFile && !coveredByGroup

    /**
     * The deepest directory every path shares, or null when they share none.
     *
     * Only absolute filesystem paths take part: a `content://` uri names a document, not
     * a place in a tree, so it is left out rather than guessed at.
     */
    fun commonParentOf(folders: List<String>): String? {
        val usable = folders.filter { it.startsWith("/") }
        if (usable.isEmpty()) return null
        var parts = usable.first().trimEnd('/').split('/')
        for (folder in usable.drop(1)) {
            val other = folder.trimEnd('/').split('/')
            val limit = minOf(parts.size, other.size)
            var i = 0
            while (i < limit && parts[i] == other[i]) i++
            parts = parts.subList(0, i)
            if (parts.isEmpty()) return null
        }
        return parts.joinToString("/").ifBlank { null }
    }

    /**
     * A chapter read from a filesystem path but flagged as a document uri (or the other way
     * round) makes the player open the wrong way, so the flag follows the uri it sits beside.
     */
    private fun SyncMapChapterEntry.withDirectPathMatchingUri(): SyncMapChapterEntry {
        val direct = when {
            fileUri.startsWith("content://") -> false
            fileUri.startsWith("/") -> true
            else -> isDirectPath
        }
        return if (direct == isDirectPath) this else copy(isDirectPath = direct)
    }

    private fun directParentOf(path: String): String? {
        if (!path.startsWith("/")) return null
        val slash = path.lastIndexOf('/')
        if (slash <= 0) return null
        return path.substring(0, slash)
    }
}
