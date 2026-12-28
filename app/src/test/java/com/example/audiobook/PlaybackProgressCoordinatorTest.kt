package com.example.audiobook

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.util.Collections

class PlaybackProgressCoordinatorTest {

    private fun threeTrackPlaylist(): List<Mp3ChapterFileMeta> = listOf(
        Mp3ChapterFileMeta(
            chapterIndex = 0,
            title = "Chapter 1",
            fileName = "001.mp3",
            fileUri = "file:///audiobook/001.mp3",
            startMs = 0L,
            endMs = 60_000L,
            durationMs = 60_000L,
            isDirectPath = true
        ),
        Mp3ChapterFileMeta(
            chapterIndex = 1,
            title = "Chapter 2",
            fileName = "002.mp3",
            fileUri = "file:///audiobook/002.mp3",
            startMs = 60_000L,
            endMs = 150_000L,
            durationMs = 90_000L,
            isDirectPath = true
        ),
        Mp3ChapterFileMeta(
            chapterIndex = 2,
            title = "Chapter 3",
            fileName = "003.mp3",
            fileUri = "file:///audiobook/003.mp3",
            startMs = 150_000L,
            endMs = 180_000L,
            durationMs = 30_000L,
            isDirectPath = true
        )
    )

    private fun hundredTrackPlaylist(): List<Mp3ChapterFileMeta> {
        var cursor = 0L
        return (0 until 100).map { idx ->
            val dur = 60_000L
            val meta = Mp3ChapterFileMeta(
                chapterIndex = idx,
                title = "Chapter ${idx + 1}",
                fileName = String.format("%03d.mp3", idx + 1),
                fileUri = "file:///audiobook/${String.format("%03d.mp3", idx + 1)}",
                startMs = cursor,
                endMs = cursor + dur,
                durationMs = dur,
                isDirectPath = true
            )
            cursor += dur
            meta
        }
    }

    @Test
    fun stopFinalizationSavesGlobalPositionAndFencesLateCallbacks() = runBlocking {
        val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val writes = Collections.synchronizedList(mutableListOf<AudiobookProgressSnapshot>())
            val coordinator = PlaybackProgressCoordinator(persistScope) { writes.add(it) }
            val playlist = threeTrackPlaylist()

            val gen = coordinator.beginSession(audiobookId = 42L)
            assertTrue(coordinator.isCurrentSession(gen, 42L))

            val finalSnap = coordinator.fenceAndFinalize { sessionGen, bookId ->
                coordinator.buildSnapshotCandidate(
                    sessionGeneration = sessionGen,
                    audiobookId = bookId,
                    isPlaylistMode = true,
                    chapterFiles = playlist,
                    mediaItemIndex = 1,
                    chapterRelativePositionMs = 10_000L,
                    durationMs = 180_000L,
                    sourceEpubKey = null,
                    syncSegments = emptyList(),
                    fallbackTotalChapters = 3
                )
            }

            assertNotNull(finalSnap)
            assertEquals(70_000L, finalSnap!!.globalPositionMs)
            assertEquals(60_000L, finalSnap.chapterOffsetMs)
            assertEquals(10_000L, finalSnap.chapterRelativePositionMs)
            assertTrue(finalSnap.isFinalStopSnapshot)
            assertFalse(coordinator.isSessionOpen())
            assertFalse(coordinator.isCurrentSession(gen, 42L))

            // Late callback with cleared playlist or valid playlist must be fenced out.
            val lateWithEmpty = coordinator.captureAndEnqueue(
                expectedGeneration = gen,
                audiobookId = 42L,
                isPlaylistMode = true,
                chapterFiles = emptyList(),
                mediaItemIndex = 1,
                chapterRelativePositionMs = 10_000L,
                durationMs = 180_000L,
                sourceEpubKey = null,
                syncSegments = emptyList(),
                fallbackTotalChapters = 3
            )
            val lateWithValid = coordinator.captureAndEnqueue(
                expectedGeneration = gen,
                audiobookId = 42L,
                isPlaylistMode = true,
                chapterFiles = playlist,
                mediaItemIndex = 0,
                chapterRelativePositionMs = 10_000L,
                durationMs = 180_000L,
                sourceEpubKey = null,
                syncSegments = emptyList(),
                fallbackTotalChapters = 3
            )
            assertNull(lateWithEmpty)
            assertNull(lateWithValid)

            coordinator.awaitIdle()
            assertEquals(1, writes.size)
            assertEquals(70_000L, writes.single().globalPositionMs)
        } finally {
            persistScope.cancel()
        }
    }

    @Test
    fun hundredthChapterPlusTenSecondsSavesExactCumulativeGlobalOffset() = runBlocking {
        val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val writes = Collections.synchronizedList(mutableListOf<AudiobookProgressSnapshot>())
            val coordinator = PlaybackProgressCoordinator(persistScope) { writes.add(it) }
            val playlist = hundredTrackPlaylist()

            coordinator.beginSession(audiobookId = 7L)
            val snap = coordinator.fenceAndFinalize { gen, bookId ->
                coordinator.buildSnapshotCandidate(
                    sessionGeneration = gen,
                    audiobookId = bookId,
                    isPlaylistMode = true,
                    chapterFiles = playlist,
                    mediaItemIndex = 99,
                    chapterRelativePositionMs = 10_000L,
                    durationMs = 6_000_000L,
                    sourceEpubKey = null,
                    syncSegments = emptyList(),
                    fallbackTotalChapters = 100
                )
            }

            coordinator.awaitIdle()
            assertNotNull(snap)
            assertEquals(99L * 60_000L + 10_000L, writes.single().globalPositionMs)
            assertEquals(99, writes.single().mediaItemIndex)
            assertEquals(10_000L, writes.single().chapterRelativePositionMs)
        } finally {
            persistScope.cancel()
        }
    }

    @Test
    fun trackThreeResolvesOffsetPlusRelativePosition() = runBlocking {
        val playlist = threeTrackPlaylist()
        val resolved = PlaybackProgressCoordinator.resolveGlobalPosition(
            isPlaylistMode = true,
            chapterFiles = playlist,
            mediaItemIndex = 2,
            chapterRelativePositionMs = 5_000L
        )
        assertNotNull(resolved)
        assertEquals(150_000L, resolved!!.chapterOffsetMs)
        assertEquals(5_000L, resolved.chapterRelativePositionMs)
        assertEquals(155_000L, resolved.globalPositionMs)
    }

    @Test
    fun playlistModeWithEmptyOrOutOfRangeMetadataFailsClosed() = runBlocking {
        assertNull(
            PlaybackProgressCoordinator.resolveGlobalPosition(
                isPlaylistMode = true,
                chapterFiles = emptyList(),
                mediaItemIndex = 1,
                chapterRelativePositionMs = 10_000L
            )
        )
        assertNull(
            PlaybackProgressCoordinator.resolveGlobalPosition(
                isPlaylistMode = true,
                chapterFiles = threeTrackPlaylist(),
                mediaItemIndex = 9,
                chapterRelativePositionMs = 10_000L
            )
        )

        val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val writes = Collections.synchronizedList(mutableListOf<AudiobookProgressSnapshot>())
            val coordinator = PlaybackProgressCoordinator(persistScope) { writes.add(it) }
            coordinator.beginSession(audiobookId = 99L)

            val refused = coordinator.captureAndEnqueue(
                audiobookId = 99L,
                isPlaylistMode = true,
                chapterFiles = emptyList(),
                mediaItemIndex = 1,
                chapterRelativePositionMs = 10_000L,
                durationMs = 180_000L,
                sourceEpubKey = null,
                syncSegments = emptyList(),
                fallbackTotalChapters = 3
            )
            assertNull(refused)

            val refusedOverride = coordinator.captureAndEnqueue(
                audiobookId = 99L,
                isPlaylistMode = true,
                chapterFiles = emptyList(),
                mediaItemIndex = 0,
                chapterRelativePositionMs = 0L,
                overrideGlobalPositionMs = 10_000L,
                durationMs = 180_000L,
                sourceEpubKey = null,
                syncSegments = emptyList(),
                fallbackTotalChapters = 3
            )
            assertNull(refusedOverride)

            coordinator.awaitIdle()
            assertTrue(writes.isEmpty())
        } finally {
            persistScope.cancel()
        }
    }

    @Test
    fun doubleFinalizationFromStopThenDestroyWritesOnlyOnce() = runBlocking {
        val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val writes = Collections.synchronizedList(mutableListOf<AudiobookProgressSnapshot>())
            val coordinator = PlaybackProgressCoordinator(persistScope) { writes.add(it) }
            val playlist = threeTrackPlaylist()

            coordinator.beginSession(audiobookId = 11L)

            val first = coordinator.fenceAndFinalize { gen, bookId ->
                coordinator.buildSnapshotCandidate(
                    sessionGeneration = gen,
                    audiobookId = bookId,
                    isPlaylistMode = true,
                    chapterFiles = playlist,
                    mediaItemIndex = 1,
                    chapterRelativePositionMs = 10_000L,
                    durationMs = 180_000L,
                    sourceEpubKey = null,
                    syncSegments = emptyList(),
                    fallbackTotalChapters = 3
                )
            }
            val second = coordinator.fenceAndFinalize { gen, bookId ->
                coordinator.buildSnapshotCandidate(
                    sessionGeneration = gen,
                    audiobookId = bookId,
                    isPlaylistMode = true,
                    chapterFiles = playlist,
                    mediaItemIndex = 0,
                    chapterRelativePositionMs = 1_000L,
                    durationMs = 180_000L,
                    sourceEpubKey = null,
                    syncSegments = emptyList(),
                    fallbackTotalChapters = 3
                )
            }

            coordinator.awaitIdle()
            assertNotNull(first)
            assertNull(second)
            assertEquals(1, writes.size)
            assertEquals(70_000L, writes.single().globalPositionMs)
        } finally {
            persistScope.cancel()
        }
    }

    @Test
    fun serializedFifoEnsuresFinalStopSnapshotWinsOverDelayedOlderWrite() = runBlocking {
        val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val firstWriteStarted = CompletableDeferred<Unit>()
            val releaseFirstWrite = CompletableDeferred<Unit>()
            val committed = Collections.synchronizedList(mutableListOf<Long>())

            val coordinator = PlaybackProgressCoordinator(persistScope) { snap ->
                if (snap.writeSequence == 1L) {
                    firstWriteStarted.complete(Unit)
                    releaseFirstWrite.await()
                }
                committed.add(snap.globalPositionMs)
            }

            val playlist = threeTrackPlaylist()
            val gen = coordinator.beginSession(audiobookId = 55L)

            val tick = coordinator.captureAndEnqueue(
                expectedGeneration = gen,
                audiobookId = 55L,
                isPlaylistMode = true,
                chapterFiles = playlist,
                mediaItemIndex = 1,
                chapterRelativePositionMs = 5_000L,
                durationMs = 180_000L,
                sourceEpubKey = null,
                syncSegments = emptyList(),
                fallbackTotalChapters = 3
            )
            assertNotNull(tick)
            firstWriteStarted.await()

            val stopSnap = coordinator.fenceAndFinalize { sessionGen, bookId ->
                coordinator.buildSnapshotCandidate(
                    sessionGeneration = sessionGen,
                    audiobookId = bookId,
                    isPlaylistMode = true,
                    chapterFiles = playlist,
                    mediaItemIndex = 1,
                    chapterRelativePositionMs = 10_000L,
                    durationMs = 180_000L,
                    sourceEpubKey = null,
                    syncSegments = emptyList(),
                    fallbackTotalChapters = 3
                )
            }
            assertNotNull(stopSnap)

            // Unblock delayed older write after final stop snapshot was already queued.
            releaseFirstWrite.complete(Unit)
            coordinator.awaitIdle()

            assertEquals(listOf(65_000L, 70_000L), committed)
        } finally {
            persistScope.cancel()
        }
    }

    @Test
    fun finalStopWriteSurvivesCancellingServiceScope() = runBlocking {
        val survivingAppScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val gate = CompletableDeferred<Unit>()
            val saved = Collections.synchronizedList(mutableListOf<Long>())
            val coordinator = PlaybackProgressCoordinator(survivingAppScope) { snap ->
                gate.await()
                saved.add(snap.globalPositionMs)
            }

            coordinator.beginSession(audiobookId = 88L)
            coordinator.fenceAndFinalize { gen, bookId ->
                coordinator.buildSnapshotCandidate(
                    sessionGeneration = gen,
                    audiobookId = bookId,
                    isPlaylistMode = true,
                    chapterFiles = threeTrackPlaylist(),
                    mediaItemIndex = 1,
                    chapterRelativePositionMs = 10_000L,
                    durationMs = 180_000L,
                    sourceEpubKey = null,
                    syncSegments = emptyList(),
                    fallbackTotalChapters = 3
                )
            }

            // Simulate M4bPlaybackService.onDestroy() cancelling serviceScope immediately.
            serviceScope.cancel()
            gate.complete(Unit)
            coordinator.awaitIdle()

            assertEquals(listOf(70_000L), saved)
        } finally {
            survivingAppScope.cancel()
        }
    }

    @Test
    fun deliberateSeekToZeroInNewSessionOverwritesPriorPosition() = runBlocking {
        val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val committed = Collections.synchronizedList(mutableListOf<Long>())
            val coordinator = PlaybackProgressCoordinator(persistScope) { committed.add(it.globalPositionMs) }
            val playlist = threeTrackPlaylist()

            val gen1 = coordinator.beginSession(audiobookId = 12L)
            coordinator.fenceAndFinalize { sessionGen, bookId ->
                coordinator.buildSnapshotCandidate(
                    sessionGeneration = sessionGen,
                    audiobookId = bookId,
                    isPlaylistMode = true,
                    chapterFiles = playlist,
                    mediaItemIndex = 2,
                    chapterRelativePositionMs = 5_000L,
                    durationMs = 180_000L,
                    sourceEpubKey = null,
                    syncSegments = emptyList(),
                    fallbackTotalChapters = 3
                )
            }

            val gen2 = coordinator.beginSession(audiobookId = 12L)
            assertTrue(gen2 > gen1)

            // Stale write from gen1 is rejected even after gen2 starts on the same book.
            assertNull(
                coordinator.captureAndEnqueue(
                    expectedGeneration = gen1,
                    audiobookId = 12L,
                    isPlaylistMode = true,
                    chapterFiles = playlist,
                    mediaItemIndex = 1,
                    chapterRelativePositionMs = 10_000L,
                    durationMs = 180_000L,
                    sourceEpubKey = null,
                    syncSegments = emptyList(),
                    fallbackTotalChapters = 3
                )
            )

            // Explicit seek to 0ms in gen2 must persist 0ms (never max with 155_000L).
            val seekZero = coordinator.captureAndEnqueue(
                expectedGeneration = gen2,
                audiobookId = 12L,
                isPlaylistMode = true,
                chapterFiles = playlist,
                mediaItemIndex = 0,
                chapterRelativePositionMs = 0L,
                overrideGlobalPositionMs = 0L,
                durationMs = 180_000L,
                sourceEpubKey = null,
                syncSegments = emptyList(),
                fallbackTotalChapters = 3
            )
            assertNotNull(seekZero)
            coordinator.awaitIdle()

            assertEquals(listOf(155_000L, 0L), committed)
        } finally {
            persistScope.cancel()
        }
    }

    @Test
    fun linkedAndUnlinkedEpubSyncSegmentMatchingIsStrict() = runBlocking {
        val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val writes = Collections.synchronizedList(mutableListOf<AudiobookProgressSnapshot>())
            val coordinator = PlaybackProgressCoordinator(persistScope) { writes.add(it) }
            val playlist = threeTrackPlaylist()
            val segments = listOf(
                SyncAlignmentSegment(chapterIndex = 1, sentenceIndex = 0, text = "First", startMs = 60_000L, endMs = 68_000L),
                SyncAlignmentSegment(chapterIndex = 1, sentenceIndex = 4, text = "Active", startMs = 68_000L, endMs = 75_000L)
            )

            // Linked audio inside a segment captures that exact segment.
            coordinator.beginSession(audiobookId = 21L)
            coordinator.fenceAndFinalize { gen, bookId ->
                coordinator.buildSnapshotCandidate(
                    sessionGeneration = gen,
                    audiobookId = bookId,
                    isPlaylistMode = true,
                    chapterFiles = playlist,
                    mediaItemIndex = 1,
                    chapterRelativePositionMs = 10_000L,
                    durationMs = 180_000L,
                    sourceEpubKey = "book://novel.epub",
                    syncSegments = segments,
                    fallbackTotalChapters = 3
                )
            }

            // Linked audio in a gap outside every segment stores matchedSegment = null.
            coordinator.beginSession(audiobookId = 21L)
            coordinator.fenceAndFinalize { gen, bookId ->
                coordinator.buildSnapshotCandidate(
                    sessionGeneration = gen,
                    audiobookId = bookId,
                    isPlaylistMode = true,
                    chapterFiles = playlist,
                    mediaItemIndex = 2,
                    chapterRelativePositionMs = 5_000L,
                    durationMs = 180_000L,
                    sourceEpubKey = "book://novel.epub",
                    syncSegments = segments,
                    fallbackTotalChapters = 3
                )
            }

            // Unlinked audio ignores segments even if supplied.
            coordinator.beginSession(audiobookId = 22L)
            coordinator.fenceAndFinalize { gen, bookId ->
                coordinator.buildSnapshotCandidate(
                    sessionGeneration = gen,
                    audiobookId = bookId,
                    isPlaylistMode = true,
                    chapterFiles = playlist,
                    mediaItemIndex = 1,
                    chapterRelativePositionMs = 10_000L,
                    durationMs = 180_000L,
                    sourceEpubKey = null,
                    syncSegments = segments,
                    fallbackTotalChapters = 3
                )
            }

            coordinator.awaitIdle()
            assertEquals(3, writes.size)
            assertEquals(1, writes[0].matchedSegment?.chapterIndex)
            assertEquals(4, writes[0].matchedSegment?.sentenceIndex)
            assertNull(writes[1].matchedSegment)
            assertNull(writes[2].matchedSegment)
        } finally {
            persistScope.cancel()
        }
    }

    @Test
    fun singleFileM4bPreservesExactGlobalPosition() = runBlocking {
        val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        try {
            val writes = Collections.synchronizedList(mutableListOf<AudiobookProgressSnapshot>())
            val coordinator = PlaybackProgressCoordinator(persistScope) { writes.add(it) }

            coordinator.beginSession(audiobookId = 31L)
            val snap = coordinator.fenceAndFinalize { gen, bookId ->
                coordinator.buildSnapshotCandidate(
                    sessionGeneration = gen,
                    audiobookId = bookId,
                    isPlaylistMode = false,
                    chapterFiles = emptyList(),
                    mediaItemIndex = 0,
                    chapterRelativePositionMs = 42_000L,
                    durationMs = 500_000L,
                    sourceEpubKey = null,
                    syncSegments = emptyList(),
                    fallbackTotalChapters = 10
                )
            }

            coordinator.awaitIdle()
            assertNotNull(snap)
            assertEquals(42_000L, writes.single().globalPositionMs)
            assertEquals(0L, writes.single().chapterOffsetMs)
        } finally {
            persistScope.cancel()
        }
    }

    @Test
    fun m4bPlaybackServiceFinalizesBeforeStoppingPlayerAndClearingPlaylist() {
        val candidates = listOf(
            File("src/main/java/com/example/audiobook/M4bPlaybackService.kt"),
            File("app/src/main/java/com/example/audiobook/M4bPlaybackService.kt")
        )
        val serviceFile = candidates.firstOrNull { it.exists() }
            ?: error("Could not locate M4bPlaybackService.kt from ${File(".").absolutePath}")
        val src = serviceFile.readText()
        val stopIdx = src.indexOf("private fun stopAndDismiss()")
        assertTrue("stopAndDismiss() must exist", stopIdx >= 0)
        val stopBody = src.substring(stopIdx, (stopIdx + 1200).coerceAtMost(src.length))
        val finalizeIdx = stopBody.indexOf("finalizeCurrentSession(")
        val exoStopIdx = stopBody.indexOf("exoPlayer?.stop()")
        val clearFilesIdx = stopBody.indexOf("playlistChapterFiles = emptyList()")
        assertTrue("stopAndDismiss() must call finalizeCurrentSession()", finalizeIdx >= 0)
        assertTrue("finalizeCurrentSession() must precede exoPlayer?.stop()", finalizeIdx < exoStopIdx)
        assertTrue("finalizeCurrentSession() must precede clearing playlistChapterFiles", finalizeIdx < clearFilesIdx)
    }
}
