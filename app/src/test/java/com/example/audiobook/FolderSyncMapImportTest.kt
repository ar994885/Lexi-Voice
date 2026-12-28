package com.example.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [FolderSyncMapImport]. Pure Kotlin, no Android dependencies, so this
 * runs on the JVM: ./gradlew testStandardDebugUnitTest
 *
 * The data these use is the shape of the first real map this feature met: 441 chapters,
 * five distinct `fileName` values, each `fileUri` in its own `Volume N` subfolder, and
 * `chapterIndex` global (0..440) rather than volume-relative. The per-volume maps in the
 * wild are the other way round, which is why the index base is never renumbered here.
 */
class FolderSyncMapImportTest {

    private val root = "/storage/0000-0000/Audiobooks/Book"

    private fun sentence(index: Int) = SyncMapSentenceEntry(
        sentenceIndex = index,
        text = "sentence $index",
        offsetMs = index * 1000L,
        endOffsetMs = index * 1000L + 900L,
        paragraphIndex = 0
    )

    private fun chapter(
        index: Int,
        fileName: String,
        uri: String,
        durationMs: Long = 60_000L,
        sentenceCount: Int = 3
    ) = SyncMapChapterEntry(
        chapterIndex = index,
        title = "Chapter $index",
        fileName = fileName,
        fileUri = uri,
        durationMs = durationMs,
        isDirectPath = uri.startsWith("/"),
        sentences = (0 until sentenceCount).map { sentence(it) }
    )

    private fun map(chapters: List<SyncMapChapterEntry>) = BookSyncMap(
        bookTitle = "I'm an Infinite Regressor but I've got stories to tell",
        author = "Sinnoa",
        sourceEpubKey = "$root/I'm an Infinite Regressor but I've got stories to tell.epub",
        sourceEpubIsDirect = true,
        chapters = chapters
    )

    /** Five volumes, each in its own subfolder, exactly as the real map has them. */
    private fun fiveVolumeMap() = map(
        (1..5).map { v ->
            chapter(v - 1, "Vol $v.m4b", "$root/Volume $v/Vol $v.m4b")
        }
    )

    @Test
    fun `five files across subfolders resolve to five chapter files and one folder`() {
        val resolution = FolderSyncMapImport.resolve(
            map = fiveVolumeMap(),
            fallbackFolderUri = root,
            exists = { _, _ -> true },
            findByFileName = { emptyList() }
        )

        assertTrue(resolution.isImportable)
        assertEquals(0, resolution.repairedPaths)
        assertEquals(0, resolution.missingPaths.size)
        // The common parent is the book folder, not Volume 1: one row covers all five.
        assertEquals(root, resolution.folderUri)

        val timeline = SyncAlignmentSerializer.flattenToTimeline(resolution.map)
        assertEquals(5, timeline.chapterFiles.size)
        // Stacked, not overlapping: the second file starts where the first ends, and the
        // timeline is the sum of the five durations.
        assertEquals(0L, timeline.chapterFiles.first().startMs)
        assertEquals(60_000L, timeline.chapterFiles[1].startMs)
        assertEquals(300_000L, timeline.totalDurationMs)
    }

    @Test
    fun `dead paths are re-found by file name when the folder moved`() {
        // The user flattened the five .m4b into one directory, so every stored path is dead.
        val flattened = map(
            (1..5).map { v ->
                chapter(v - 1, "Vol $v.m4b", "$root/Volume $v/Vol $v.m4b")
            }
        )
        val onDisk = (1..5).associate { v ->
            "Vol $v.m4b" to "$root/Vol $v.m4b"
        }

        val resolution = FolderSyncMapImport.resolve(
            map = flattened,
            fallbackFolderUri = root,
            exists = { _, _ -> false },
            findByFileName = { name -> listOfNotNull(onDisk[name]) }
        )

        assertTrue(resolution.isImportable)
        assertEquals(5, resolution.repairedPaths)
        assertEquals(0, resolution.missingPaths.size)
        assertEquals("$root/Vol 3.m4b", resolution.map.chapters[2].fileUri)
        assertEquals(root, resolution.folderUri)
    }

    @Test
    fun `a folder whose audio is gone is not importable and names every missing file`() {
        val resolution = FolderSyncMapImport.resolve(
            map = fiveVolumeMap(),
            fallbackFolderUri = root,
            exists = { _, _ -> false },
            findByFileName = { emptyList() }
        )

        assertFalse(resolution.isImportable)
        assertEquals(5, resolution.missingPaths.size)
        assertEquals("$root/Volume 1/Vol 1.m4b", resolution.missingPaths.first())
        // Nothing was rewritten: a chapter is left as the map had it.
        assertEquals("$root/Volume 1/Vol 1.m4b", resolution.map.chapters.first().fileUri)
    }

    @Test
    fun `a blank uri falls back to the file name and reports the name when that misses`() {
        val resolution = FolderSyncMapImport.resolve(
            map = map(listOf(chapter(0, "Vol 1.m4b", ""))),
            fallbackFolderUri = root,
            exists = { _, _ -> false },
            findByFileName = { emptyList() }
        )

        assertFalse(resolution.isImportable)
        assertEquals(listOf("Vol 1.m4b"), resolution.missingPaths)
    }

    @Test
    fun `volume relative chapter indices are imported as given`() {
        // One volume's map: 0..98 is a legitimate base and must not be renumbered.
        val perVolume = map(
            (0..98).map { i -> chapter(i, "Vol 2.m4b", "$root/Volume 2/Vol 2.m4b") }
        )

        val resolution = FolderSyncMapImport.resolve(
            map = perVolume,
            fallbackFolderUri = root,
            exists = { _, _ -> true },
            findByFileName = { emptyList() }
        )

        assertTrue(resolution.isImportable)
        assertEquals(99, resolution.map.chapters.size)
        assertEquals(0, resolution.map.chapters.first().chapterIndex)
        assertEquals(98, resolution.map.chapters.last().chapterIndex)

        val timeline = SyncAlignmentSerializer.flattenToTimeline(resolution.map)
        assertEquals(99, timeline.chapters.size)
        // 99 chapters, all in one file: the timeline is the sum, so chapter 98 is not at 0.
        assertEquals(99 * 60_000L, timeline.totalDurationMs)
        assertEquals(98 * 60_000L, timeline.chapters.last().startMs)
    }

    @Test
    fun `chapters are ordered by chapter index whatever order the map lists them in`() {
        val shuffled = map(
            listOf(
                chapter(2, "c.m4b", "$root/c.m4b"),
                chapter(0, "a.m4b", "$root/a.m4b"),
                chapter(1, "b.m4b", "$root/b.m4b")
            )
        )

        val resolution = FolderSyncMapImport.resolve(
            map = shuffled,
            fallbackFolderUri = root,
            exists = { _, _ -> true },
            findByFileName = { emptyList() }
        )

        assertEquals(listOf(0, 1, 2), resolution.map.chapters.map { it.chapterIndex })
        assertEquals(listOf("a.m4b", "b.m4b", "c.m4b"), resolution.map.chapters.map { it.fileName })
    }

    @Test
    fun `content uris keep their flag and fall back to the picked folder`() {
        val tree = "content://com.android.externalstorage.documents/tree/0000-0000%3AAudiobooks"
        val resolution = FolderSyncMapImport.resolve(
            map = map(
                listOf(
                    chapter(0, "Vol 1.m4b", "content://media/1.m4b"),
                    chapter(1, "Vol 2.m4b", "content://media/2.m4b")
                )
            ),
            fallbackFolderUri = tree,
            exists = { _, _ -> true },
            findByFileName = { emptyList() }
        )

        assertTrue(resolution.isImportable)
        assertFalse(resolution.map.chapters.first().isDirectPath)
        // No filesystem path to share, so the folder the user picked stands.
        assertEquals(tree, resolution.folderUri)
    }

    @Test
    fun `a repaired path takes the flag of the uri it was repaired to`() {
        val resolution = FolderSyncMapImport.resolve(
            map = map(listOf(chapter(0, "Vol 1.m4b", "/gone/Vol 1.m4b"))),
            fallbackFolderUri = "content://tree/root",
            exists = { _, _ -> false },
            findByFileName = { listOf("content://media/1.m4b") }
        )

        assertEquals("content://media/1.m4b", resolution.map.chapters.first().fileUri)
        assertFalse(resolution.map.chapters.first().isDirectPath)
    }

    @Test
    fun `common parent of the volume folders is the book folder`() {
        assertEquals(
            root,
            FolderSyncMapImport.commonParentOf(
                listOf("$root/Volume 1", "$root/Volume 2", "$root/Volume 5")
            )
        )
    }

    @Test
    fun `common parent is null when the paths share no directory`() {
        assertNull(FolderSyncMapImport.commonParentOf(listOf("/sdcard/a", "/storage/b")))
        assertNull(FolderSyncMapImport.commonParentOf(emptyList()))
        assertNull(FolderSyncMapImport.commonParentOf(listOf("content://media/1")))
    }

    @Test
    fun `re-importing the same folder resolves to the same row key`() {
        // The row is keyed "folder://<folderUri>", so the same folder must resolve to the
        // same parent every time or a second import would add a second row.
        val first = FolderSyncMapImport.resolve(
            fiveVolumeMap(), root, { _, _ -> true }, { emptyList() }
        )
        val second = FolderSyncMapImport.resolve(
            fiveVolumeMap(), root, { _, _ -> true }, { emptyList() }
        )

        assertEquals(first.folderUri, second.folderUri)
        assertEquals("folder://$root", "folder://${first.folderUri}")
    }

    @Test
    fun `sentences survive resolution untouched`() {
        val resolution = FolderSyncMapImport.resolve(
            fiveVolumeMap(), root, { _, _ -> true }, { emptyList() }
        )

        assertEquals(3, resolution.map.chapters.first().sentences.size)
        assertEquals("sentence 0", resolution.map.chapters.first().sentences.first().text)
        assertEquals(0L, resolution.map.chapters.first().sentences.first().offsetMs)
    }

    // --- what the scan may add, and what it must not add beside a folder audiobook ---

    @Test
    fun `a file with no row and no group gets a standalone row`() {
        assertTrue(FolderSyncMapImport.shouldCreateStandaloneRow(hasRowForFile = false, coveredByGroup = false))
    }

    @Test
    fun `a file that already has a row is not added again`() {
        assertFalse(FolderSyncMapImport.shouldCreateStandaloneRow(hasRowForFile = true, coveredByGroup = false))
    }

    @Test
    fun `a file a folder audiobook already plays gets no row of its own`() {
        // This is the rule that stops a refresh re-splitting one book into a row per file.
        assertFalse(FolderSyncMapImport.shouldCreateStandaloneRow(hasRowForFile = false, coveredByGroup = true))
    }

    @Test
    fun `a file both covered and already rowed is still not added`() {
        assertFalse(FolderSyncMapImport.shouldCreateStandaloneRow(hasRowForFile = true, coveredByGroup = true))
    }

    // --- a name that matches two files is a question, not a repair ---

    @Test
    fun `two files with the same name are reported instead of picking one`() {
        // Every volume of a series holds a Vol 1.m4b; binding to the first walk order match
        // plays the wrong book.
        val resolution = FolderSyncMapImport.resolve(
            map = fiveVolumeMap(),
            fallbackFolderUri = root,
            exists = { _, _ -> false },
            findByFileName = { name -> listOf("$root/Volume 1/$name", "$root/Volume 2/$name") }
        )

        assertFalse(resolution.isImportable)
        assertEquals(5, resolution.ambiguousNames.size)
        assertEquals("Vol 1.m4b", resolution.ambiguousNames.first())
        // Nothing was bound to a guess.
        assertEquals("$root/Volume 1/Vol 1.m4b", resolution.map.chapters.first().fileUri)
    }

    @Test
    fun `one match is still repaired to`() {
        val resolution = FolderSyncMapImport.resolve(
            map = fiveVolumeMap(),
            fallbackFolderUri = root,
            exists = { _, _ -> false },
            findByFileName = { name -> listOf("$root/$name") }
        )

        assertTrue(resolution.isImportable)
        assertEquals(0, resolution.ambiguousNames.size)
        assertEquals("$root/Vol 1.m4b", resolution.map.chapters.first().fileUri)
    }

    // --- one playlist entry per file, and maps that cannot be represented that way ---

    private fun fileEntry(uri: String, startMs: Long, endMs: Long, index: Int = 0) =
        Mp3ChapterFileMeta(
            chapterIndex = index,
            title = "ch$index",
            fileName = uri.substringAfterLast('/'),
            fileUri = uri,
            startMs = startMs,
            endMs = endMs,
            durationMs = endMs - startMs,
            isDirectPath = true
        )

    @Test
    fun `chapters of one file collapse into one playlist entry spanning them`() {
        val files = listOf(
            fileEntry("/a/Vol 1.m4b", 0, 60_000, 0),
            fileEntry("/a/Vol 1.m4b", 60_000, 120_000, 1),
            fileEntry("/a/Vol 2.m4b", 120_000, 180_000, 2)
        )

        val playlist = FolderSyncMapImport.playlistFilesFor(files)

        assertEquals(2, playlist?.size)
        assertEquals("/a/Vol 1.m4b", playlist?.get(0)?.fileUri)
        assertEquals(0L, playlist?.get(0)?.startMs)
        assertEquals(120_000L, playlist?.get(0)?.endMs)
        assertEquals(120_000L, playlist?.get(0)?.durationMs)
        assertEquals(1, playlist?.get(1)?.chapterIndex)
    }

    @Test
    fun `a map that returns to an earlier file is refused`() {
        // A -> B -> A cannot be one range per file: collapsing it would give A a span that
        // covers B's chapters, so every seek into that span would land in the wrong file.
        val files = listOf(
            fileEntry("/a/Vol 1.m4b", 0, 60_000, 0),
            fileEntry("/a/Vol 2.m4b", 60_000, 120_000, 1),
            fileEntry("/a/Vol 1.m4b", 120_000, 180_000, 2)
        )

        assertNull(FolderSyncMapImport.playlistFilesFor(files))
    }

    @Test
    fun `one chapter per file is left exactly as it was`() {
        val files = (0 until 3).map { i -> fileEntry("/a/$i.mp3", i * 60_000L, (i + 1) * 60_000L, i) }

        val playlist = FolderSyncMapImport.playlistFilesFor(files)

        assertEquals(3, playlist?.size)
        assertEquals(listOf("/a/0.mp3", "/a/1.mp3", "/a/2.mp3"), playlist?.map { it.fileUri })
        assertEquals(listOf(0, 1, 2), playlist?.map { it.chapterIndex })
    }

    // --- the timing file an import leaves behind ---

    @Test
    fun `a map with no sentence timings leaves no timing file`() {
        // Keeping the previous map's timings would point the reader at sentence times for
        // audio that has been replaced.
        assertNull(FolderSyncMapImport.syncPathAfterImport(hasSentences = false, resolvedPath = null))
        assertNull(
            FolderSyncMapImport.syncPathAfterImport(
                hasSentences = false,
                resolvedPath = "/storage/0000-0000/Book/sync_map.json"
            )
        )
    }

    @Test
    fun `a map with timings keeps the path it resolved to`() {
        assertEquals(
            "/storage/0000-0000/Book/sync_map.json",
            FolderSyncMapImport.syncPathAfterImport(
                hasSentences = true,
                resolvedPath = "/storage/0000-0000/Book/sync_map.json"
            )
        )
    }
    @Test
    fun indexedFolderRepairsManyPathsButDoesNotTrustOutsideUris() {
        val entries = (0 until 500).map { i -> "Chapter $i.mp3" to "$root/Chapter $i.mp3" }
        val index = FolderSyncMapImport.AudioFolderIndex(entries)
        val old = map((0 until 500).map { i -> chapter(i, "Chapter $i.mp3", "/elsewhere/Chapter $i.mp3", sentenceCount = 0) })
        val result = FolderSyncMapImport.resolve(
            old, root, { uri, _ -> index.contains(uri) }, index::candidates
        )
        assertTrue(result.isImportable)
        assertEquals(500, result.repairedPaths)
        assertEquals(entries.map { it.second }, result.map.chapters.map { it.fileUri })
        assertFalse(index.contains("/elsewhere/Chapter 0.mp3"))
    }

    @Test
    fun indexedFolderPreservesAmbiguityAndExactSelectedPath() {
        val first = "$root/one/Chapter.mp3"
        val second = "$root/two/chapter.mp3"
        val index = FolderSyncMapImport.AudioFolderIndex(
            listOf("Chapter.mp3" to first, "chapter.mp3" to second, "Chapter.mp3" to first)
        )
        assertEquals(setOf(first, second), index.candidates("CHAPTER.MP3").toSet())
        val stale = map(listOf(chapter(0, "Chapter.mp3", "/outside/Chapter.mp3")))
        val ambiguous = FolderSyncMapImport.resolve(stale, root, { uri, _ -> index.contains(uri) }, index::candidates)
        assertFalse(ambiguous.isImportable)
        assertEquals(listOf("Chapter.mp3"), ambiguous.ambiguousNames)
        val selected = map(listOf(chapter(0, "Chapter.mp3", first)))
        val resolved = FolderSyncMapImport.resolve(selected, root, { uri, _ -> index.contains(uri) }, index::candidates)
        assertTrue(resolved.isImportable)
        assertEquals(first, resolved.map.chapters.single().fileUri)
    }

    @Test
    fun malformedDurationRejectedBeforeFlatteningAndScanKeepsValidChapters() {
        val chapters = listOf(
            chapter(0, "1.mp3", "$root/1.mp3", 1_500L, 0),
            chapter(1, "2.mp3", "$root/2.mp3", -200L, 0),
            chapter(2, "3.mp3", "$root/3.mp3", 1_600L, 0)
        )
        val bad = map(chapters)
        assertTrue(FolderSyncMapImport.timingProblem(bad)!!.contains("2.mp3"))
        val usable = FolderSyncMapImport.usableTimingsForScan(bad)
        assertEquals(listOf(chapters[0], chapters[2]), usable!!.chapters)
        assertNull(FolderSyncMapImport.timingProblem(map(chapters.map { it.copy(durationMs = 1_568L) })))
        assertTrue(FolderSyncMapImport.timingProblem(map(listOf(chapters[0].copy(durationMs = 0L)))) != null)
        assertTrue(FolderSyncMapImport.timingProblem(map(listOf(chapters[0].copy(durationMs = Long.MAX_VALUE)))) != null)
    }

    @Test
    fun outOfBoundsSentenceAndChapterOffsetAreRejected() {
        val valid = chapter(0, "1.mp3", "$root/1.mp3")
        assertNull(FolderSyncMapImport.timingProblem(map(listOf(valid)).copy(chapterOffset = 99)))
        assertTrue(FolderSyncMapImport.timingProblem(map(listOf(valid.copy(chapterIndex = Int.MAX_VALUE))).copy(chapterOffset = 1)) != null)
        for ((start, end) in listOf(-1L to 5L, 10L to 5L, 10L to 60_001L)) {
            val bad = valid.copy(sentences = listOf(sentence(0).copy(offsetMs = start, endOffsetMs = end)))
            assertTrue(FolderSyncMapImport.timingProblem(map(listOf(bad))) != null)
        }
    }

    @Test
    fun missingMapEntriesReportedAndRepeatedFileCountsOnlyOnce() {
        val a = "$root/1.m4b"
        val b = "$root/2.mp3"
        val c = "$root/3.mp3"
        val index = FolderSyncMapImport.AudioFolderIndex(listOf("1.m4b" to a, "2.mp3" to b, "3.mp3" to c))
        val listed = listOf(chapter(0, "1.m4b", a), chapter(1, "1.m4b", a), chapter(2, "2.mp3", b))
        val warning = index.coverageProblem(listed)!!
        assertTrue(warning.contains("2 of 3 audio files"))
        assertTrue(warning.contains("3.mp3"))
        assertNull(index.coverageProblem(listed + chapter(3, "3.mp3", c)))
    }

    @Test
    fun exactUriWithConflictingFileNameIsNotTrusted() {
        val a = "$root/1.mp3"
        val b = "$root/2.mp3"
        val index = FolderSyncMapImport.AudioFolderIndex(listOf("1.mp3" to a, "2.mp3" to b))
        val wrong = map(listOf(chapter(0, "2.mp3", a)))
        val resolved = FolderSyncMapImport.resolve(wrong, root, { uri, _ -> index.contains(uri) }, index::candidates, index::matchesName)
        assertEquals(b, resolved.map.chapters.single().fileUri)
        assertEquals(1, resolved.repairedPaths)
    }

    @Test
    fun validShortDurationAndEndOfChapterTimingRemainBounded() {
        val first = chapter(0, "1.mp3", "$root/1.mp3", 85L, 0).copy(
            sentences = listOf(sentence(0).copy(offsetMs = 70L, endOffsetMs = 85L))
        )
        val second = chapter(1, "2.mp3", "$root/2.mp3", 120L, 0)
        val source = map(listOf(first, second))
        assertNull(FolderSyncMapImport.timingProblem(source))
        val timeline = SyncAlignmentSerializer.flattenToTimeline(source)
        assertEquals(85L, timeline.chapterFiles[1].startMs)
        assertEquals(205L, timeline.totalDurationMs)
        assertEquals(85L, timeline.segments.single().endMs)
    }
}
