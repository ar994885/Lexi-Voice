package com.example.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Unit tests for [AudioFileIdentity]. Pure Kotlin, no Android dependencies, so this runs on
 * the JVM: ./gradlew testStandardDebugUnitTest
 *
 * The case these exist for: the same `.m4b` on the SD card is an absolute path to the
 * directory scan, a `content://…/document/…` uri to the folder picker, and a `media/<id>` uri
 * to MediaStore. Comparing those strings says "three different files", which let a refresh add
 * a standalone row beside the folder audiobook that already played the file.
 */
class AudioFileIdentityTest {

    // Keys are lower-cased, because the volumes these live on are case-insensitive.
    private val sdFile = "0000-0000:audiobooks/book/volume 1/vol 1.m4b"
    private val sdPath = "/storage/0000-0000/Audiobooks/Book/Volume 1/Vol 1.m4b"
    private val sdTreeUri =
        "content://com.android.externalstorage.documents/tree/0000-0000%3AAudiobooks/" +
            "document/0000-0000%3AAudiobooks%2FBook%2FVolume%201%2FVol%201.m4b"

    @Test
    fun `the SD card path and the folder picker uri are the same file`() {
        assertEquals(sdFile, AudioFileIdentity.of(sdPath))
        assertEquals(sdFile, AudioFileIdentity.of(sdTreeUri))
        assertTrue(AudioFileIdentity.sameFile(sdPath, sdTreeUri))
    }

    @Test
    fun `internal storage has three spellings and they agree`() {
        val byPath = AudioFileIdentity.of("/storage/emulated/0/Audiobooks/Book/Vol 1.m4b")
        val byShortPath = AudioFileIdentity.of("/sdcard/Audiobooks/Book/Vol 1.m4b")
        val byDocumentId = AudioFileIdentity.of(
            "content://com.android.externalstorage.documents/document/primary%3AAudiobooks%2FBook%2FVol%201.m4b"
        )

        assertEquals("primary:audiobooks/book/vol 1.m4b", byPath)
        assertEquals(byPath, byShortPath)
        assertEquals(byPath, byDocumentId)
    }

    @Test
    fun `a MediaStore row matches the path of the same file`() {
        // MediaStore's name for internal storage is external_primary, not primary.
        val byMediaStore = AudioFileIdentity.fromMediaStore(
            volumeName = "external_primary",
            relativePath = "Audiobooks/Book/",
            displayName = "Vol 1.m4b"
        )

        assertEquals(
            AudioFileIdentity.of("/storage/emulated/0/Audiobooks/Book/Vol 1.m4b"),
            byMediaStore
        )
    }

    @Test
    fun `a MediaStore row on the SD card matches the path on the SD card`() {
        val byMediaStore = AudioFileIdentity.fromMediaStore(
            volumeName = "0000-0000",
            relativePath = "Audiobooks/Book/Volume 1/",
            displayName = "Vol 1.m4b"
        )

        assertEquals(sdFile, byMediaStore)
        assertEquals(AudioFileIdentity.of(sdPath), byMediaStore)
    }

    @Test
    fun `the same file name in two folders is two files`() {
        // Not matched by name alone: every volume of the series has a Vol 1.m4b.
        val volumeOne = AudioFileIdentity.of("/storage/0000-0000/Audiobooks/Book/Volume 1/Vol 1.m4b")
        val volumeTwo = AudioFileIdentity.of("/storage/0000-0000/Audiobooks/Book/Volume 2/Vol 1.m4b")

        assertNotEquals(volumeOne, volumeTwo)
        assertFalse(
            AudioFileIdentity.sameFile(
                "/storage/0000-0000/Audiobooks/Book/Volume 1/Vol 1.m4b",
                "/storage/0000-0000/Audiobooks/Book/Volume 2/Vol 1.m4b"
            )
        )
    }

    @Test
    fun `the same name and size on two volumes is two files`() {
        val card = AudioFileIdentity.fromMediaStore("0000-0000", "Audiobooks/", "Vol 1.m4b")
        val internal = AudioFileIdentity.fromMediaStore("external_primary", "Audiobooks/", "Vol 1.m4b")

        assertNotEquals(card, internal)
    }

    @Test
    fun `matching ignores case, because the volumes do`() {
        assertEquals(
            AudioFileIdentity.of("/storage/0000-0000/Audiobooks/Book/VOL 1.M4B"),
            AudioFileIdentity.of("/storage/0000-0000/Audiobooks/Book/Vol 1.m4b")
        )
    }

    @Test
    fun `a plus sign is not a space`() {
        // URLDecoder would fold these together; a path is not a query string.
        assertNotEquals(
            AudioFileIdentity.of("/storage/0000-0000/Audiobooks/Vol 1+2.m4b"),
            AudioFileIdentity.of("/storage/0000-0000/Audiobooks/Vol 1 2.m4b")
        )
    }

    @Test
    fun `a raw document id is resolved as the path it carries`() {
        // SAF hands out `raw:/storage/…` for some providers; the volume must not be counted
        // twice, and the result must equal the plain path.
        val byRawId = AudioFileIdentity.of(
            "content://com.android.externalstorage.documents/document/" +
                "0000-0000%3Araw%3A%2Fstorage%2F0000-0000%2FAudiobooks%2FBook%2FVol%201.m4b"
        )

        assertEquals("0000-0000:audiobooks/book/vol 1.m4b", byRawId)
        assertEquals(
            AudioFileIdentity.of("/storage/0000-0000/Audiobooks/Book/Vol 1.m4b"),
            byRawId
        )
    }

    @Test
    fun `a uri that names nothing resolvable is null, not a wrong guess`() {
        // A MediaStore id carries no path, so it is matched through fromMediaStore instead.
        assertNull(AudioFileIdentity.of("content://media/external/audio/media/1234"))
        assertNull(AudioFileIdentity.of(""))
        assertNull(AudioFileIdentity.of("   "))
        assertNull(AudioFileIdentity.of("Vol 1.m4b"))
        assertNull(AudioFileIdentity.fromMediaStore(null, null, ""))
        assertNull(AudioFileIdentity.of("/storage/0000-0000"))
    }

    @Test
    fun `two unresolvable uris never match each other`() {
        assertFalse(AudioFileIdentity.sameFile("content://media/x/1", "content://media/x/2"))
        assertFalse(AudioFileIdentity.sameFile("", ""))
    }

    // --- grouping MediaStore results, and when a row may be removed as a duplicate ---

    @Test
    fun `two files that share a name and a size do not group together`() {
        // Same name, same size, different folders: two books. Grouping on name+size treated
        // them as one and the cleanup then deleted the other file's library entry.
        val volumeOne = AudioFileIdentity.groupingKey(
            AudioFileIdentity.fromMediaStore("0000-0000", "Audiobooks/Book/Volume 1/", "Vol 1.m4b"),
            "content://media/external/audio/media/1"
        )
        val volumeTwo = AudioFileIdentity.groupingKey(
            AudioFileIdentity.fromMediaStore("0000-0000", "Audiobooks/Book/Volume 2/", "Vol 1.m4b"),
            "content://media/external/audio/media/2"
        )

        assertNotEquals(volumeOne, volumeTwo)
    }

    @Test
    fun `the same file seen by two collections groups together`() {
        // The audio and files collections hand out different ids for one file; the volume and
        // path are what say it is the same file, and collapsing those rows is the point.
        val fromAudio = AudioFileIdentity.groupingKey(
            AudioFileIdentity.fromMediaStore("0000-0000", "Audiobooks/Book/", "Vol 1.m4b"),
            "content://media/external/audio/media/7"
        )
        val fromFiles = AudioFileIdentity.groupingKey(
            AudioFileIdentity.fromMediaStore("0000-0000", "Audiobooks/Book/", "Vol 1.m4b"),
            "content://media/external/files/7"
        )

        assertEquals(fromAudio, fromFiles)
    }

    @Test
    fun `an unknown identity falls back to the uri and stays on its own`() {
        val first = AudioFileIdentity.groupingKey(null, "content://media/external/audio/media/1")
        val second = AudioFileIdentity.groupingKey(null, "content://media/external/audio/media/2")

        assertNotEquals(first, second)
        // The same candidate grouped with itself is still one group.
        assertEquals(first, AudioFileIdentity.groupingKey(null, "content://media/external/audio/media/1"))
    }


    @Test
    fun `a missing volume or path is unknown, not a guess`() {
        // Defaulting to internal storage, or to the root of it, invents a location and then
        // matches a file nobody said this was. Both halves are required.
        assertNull(AudioFileIdentity.fromMediaStore(null, "Audiobooks/", "Vol 1.m4b"))
        assertNull(AudioFileIdentity.fromMediaStore("   ", "Audiobooks/", "Vol 1.m4b"))
        assertNull(AudioFileIdentity.fromMediaStore("external_primary", null, "Vol 1.m4b"))
        assertNull(AudioFileIdentity.fromMediaStore("external_primary", "   ", "Vol 1.m4b"))
        assertNull(AudioFileIdentity.fromMediaStore(null, null, "Vol 1.m4b"))
    }

    @Test
    fun `an unknown identity groups on its own uri, not with a guess`() {
        val first = AudioFileIdentity.groupingKey(
            AudioFileIdentity.fromMediaStore(null, "Audiobooks/", "Vol 1.m4b"),
            "content://media/external/audio/media/1"
        )
        val second = AudioFileIdentity.groupingKey(
            AudioFileIdentity.fromMediaStore(null, "Audiobooks/", "Vol 1.m4b"),
            "content://media/external/audio/media/2"
        )

        assertNotEquals(first, second)
    }
}
