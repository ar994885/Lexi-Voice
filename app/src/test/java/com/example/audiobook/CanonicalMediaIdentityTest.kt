package com.example.audiobook

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CanonicalMediaIdentityTest {

    @Test
    fun `provable file routes resolve to identical canonical keys on verified case-insensitive volumes`() {
        val fromFileScheme = CanonicalMediaIdentity.fileIdentityOf(
            "file:///storage/emulated/0/Books/Dune%20Vol%201.epub"
        )
        val fromAbsPath = CanonicalMediaIdentity.fileIdentityOf(
            "/storage/emulated/0/Books/Dune Vol 1.epub"
        )
        val fromSdcardAlias = CanonicalMediaIdentity.fileIdentityOf(
            "/sdcard/Books/dune vol 1.epub"
        )
        val fromSafDoc = CanonicalMediaIdentity.fileIdentityOf(
            "content://com.android.externalstorage.documents/document/primary%3ABooks%2FDune%20Vol%201.epub"
        )
        val fromSafTree = CanonicalMediaIdentity.fileIdentityOf(
            "content://com.android.externalstorage.documents/tree/primary%3ABooks/document/primary%3ABooks%2FDune%20Vol%201.epub"
        )
        val fromSafRaw = CanonicalMediaIdentity.fileIdentityOf(
            "content://com.android.externalstorage.documents/document/primary%3Araw%3A%2Fstorage%2Femulated%2F0%2FBooks%2FDune%20Vol%201.epub"
        )
        val fromMediaStore = CanonicalMediaIdentity.fromMediaStore(
            volumeName = "external_primary",
            relativePath = "Books/",
            displayName = "Dune Vol 1.epub"
        )

        val expected = "primary:books/dune vol 1.epub"
        assertEquals(expected, fromFileScheme)
        assertEquals(expected, fromAbsPath)
        assertEquals(expected, fromSdcardAlias)
        assertEquals(expected, fromSafDoc)
        assertEquals(expected, fromSafTree)
        assertEquals(expected, fromSafRaw)
        assertEquals(expected, fromMediaStore)
    }

    @Test
    fun `SD card hex UUID volume is treated as case-insensitive and distinct from primary`() {
        val sdUpper = CanonicalMediaIdentity.fileIdentityOf("/storage/ABCD-1234/Audiobooks/Book/VOL 1.M4B")
        val sdLower = CanonicalMediaIdentity.fileIdentityOf("/storage/abcd-1234/audiobooks/book/vol 1.m4b")
        val sdMediaStore = CanonicalMediaIdentity.fromMediaStore("ABCD-1234", "Audiobooks/Book/", "Vol 1.m4b")
        val internal = CanonicalMediaIdentity.fromMediaStore("external_primary", "Audiobooks/Book/", "Vol 1.m4b")

        assertEquals("abcd-1234:audiobooks/book/vol 1.m4b", sdUpper)
        assertEquals(sdUpper, sdLower)
        assertEquals(sdUpper, sdMediaStore)
        assertNotEquals(sdUpper, internal)
        assertTrue(CanonicalMediaIdentity.isVerifiedCaseInsensitiveVolume("primary"))
        assertTrue(CanonicalMediaIdentity.isVerifiedCaseInsensitiveVolume("abcd-1234"))
    }

    @Test
    fun `unverified custom volume preserves exact path and volume casing`() {
        assertFalse(CanonicalMediaIdentity.isVerifiedCaseInsensitiveVolume("CustomVol"))
        val upper = CanonicalMediaIdentity.fileIdentityOf("/mnt/CustomVol/Books/Dune.epub")
        val lower = CanonicalMediaIdentity.fileIdentityOf("/mnt/CustomVol/Books/dune.epub")
        val differentVolCase = CanonicalMediaIdentity.fileIdentityOf("/mnt/customvol/Books/Dune.epub")

        assertEquals("CustomVol:Books/Dune.epub", upper)
        assertEquals("CustomVol:Books/dune.epub", lower)
        assertNotEquals(upper, lower)
        assertNotEquals(upper, differentVolCase)
    }

    @Test
    fun `folder identity supports volume root and root-safe boundary matching`() {
        val rootTree = CanonicalMediaIdentity.folderIdentityOf(
            "content://com.android.externalstorage.documents/tree/primary%3A"
        )
        val rootSlash = CanonicalMediaIdentity.folderFromMediaStore("external_primary", "/")
        assertEquals("primary:", rootTree)
        assertEquals("primary:", rootSlash)

        assertTrue(CanonicalMediaIdentity.isWithinFolderBoundary("primary:music/01.mp3", "primary:"))
        assertTrue(CanonicalMediaIdentity.isWithinFolderBoundary("primary:", "primary:"))
        assertFalse(CanonicalMediaIdentity.isWithinFolderBoundary("0000-0000:music/01.mp3", "primary:"))

        assertTrue(CanonicalMediaIdentity.isWithinFolderBoundary("primary:music", "primary:music"))
        assertTrue(CanonicalMediaIdentity.isWithinFolderBoundary("primary:music/album/01.mp3", "primary:music"))
        assertFalse(CanonicalMediaIdentity.isWithinFolderBoundary("primary:musicology/01.mp3", "primary:music"))
        assertFalse(CanonicalMediaIdentity.isWithinFolderBoundary("primary:audiobooks/01.mp3", "primary:music"))
    }

    @Test
    fun `parentFolderIdentityOfFile extracts containing folder including volume root`() {
        assertEquals(
            "primary:books/scifi",
            CanonicalMediaIdentity.parentFolderIdentityOfFile("primary:books/scifi/dune.epub")
        )
        assertEquals(
            "primary:",
            CanonicalMediaIdentity.parentFolderIdentityOfFile("primary:dune.epub")
        )
        assertNull(CanonicalMediaIdentity.parentFolderIdentityOfFile(null))
        assertNull(CanonicalMediaIdentity.parentFolderIdentityOfFile("invalid"))
    }

    @Test
    fun `plus signs and literal percents survive normalization and UTF-8 percent runs decode in one pass`() {
        assertEquals(
            "primary:books/a+b c.epub",
            CanonicalMediaIdentity.fileIdentityOf(
                "content://com.android.externalstorage.documents/document/primary%3ABooks%2FA+B%20C.epub"
            )
        )
        assertNotEquals(
            CanonicalMediaIdentity.fileIdentityOf("/storage/emulated/0/Books/A+B.epub"),
            CanonicalMediaIdentity.fileIdentityOf("/storage/emulated/0/Books/A B.epub")
        )

        // Multi-byte UTF-8 (%C3%A9 = é), encoded plus (%2B), encoded percent (%25) decoded in one pass only:
        val safEncoded = CanonicalMediaIdentity.fileIdentityOf(
            "content://com.android.externalstorage.documents/document/primary%3ABooks%2FCaf%C3%A9+100%25%20Guide%2B2.epub"
        )
        val rawPath = CanonicalMediaIdentity.fileIdentityOf(
            "/storage/emulated/0/Books/Café+100% Guide+2.epub"
        )
        val fileUri = CanonicalMediaIdentity.fileIdentityOf(
            "file:///storage/emulated/0/Books/Caf%C3%A9%2B100%25%20Guide+2.epub"
        )
        val mediaStore = CanonicalMediaIdentity.fromMediaStore(
            "external_primary",
            "Books/",
            "Café+100% Guide+2.epub"
        )
        assertEquals("primary:books/café+100% guide+2.epub", safEncoded)
        assertEquals(safEncoded, rawPath)
        assertEquals(safEncoded, fileUri)
        assertEquals(safEncoded, mediaStore)

        // Single-pass decoding: a literal "%20" in a filename (encoded as "%2520" in a URI, or verbatim in raw/MediaStore)
        // stays "%20" and does not collapse into "A Guide.epub".
        val literalPct20Raw = CanonicalMediaIdentity.fileIdentityOf("/storage/emulated/0/Books/A%20Guide.epub")
        val literalPct20Saf = CanonicalMediaIdentity.fileIdentityOf(
            "content://com.android.externalstorage.documents/document/primary%3ABooks%2FA%2520Guide.epub"
        )
        val literalSpaceRaw = CanonicalMediaIdentity.fileIdentityOf("/storage/emulated/0/Books/A Guide.epub")
        assertEquals("primary:books/a%20guide.epub", literalPct20Raw)
        assertEquals(literalPct20Raw, literalPct20Saf)
        assertNotEquals(literalPct20Raw, literalSpaceRaw)
        assertEquals("100%ZZ+ok", CanonicalMediaIdentity.percentDecode("100%ZZ+ok"))

        assertNull(CanonicalMediaIdentity.fileIdentityOf("/storage/emulated/0/Books/../Secret.epub"))
        assertNull(CanonicalMediaIdentity.fileIdentityOf("/storage/emulated/0/Books/./Dune.epub"))
        assertNull(CanonicalMediaIdentity.fromMediaStore("external_primary", "Books/../", "Dune.epub"))
        assertNull(CanonicalMediaIdentity.fileIdentityOf("content://media/external/audio/media/42"))
        assertNull(CanonicalMediaIdentity.fileIdentityOf("content://com.android.providers.downloads.documents/document/123"))
        assertNull(CanonicalMediaIdentity.fromMediaStore(null, "Books/", "Dune.epub"))
        assertNull(CanonicalMediaIdentity.fromMediaStore("external_primary", null, "Dune.epub"))
        assertNull(CanonicalMediaIdentity.fileIdentityOf("/storage/emulated/0/"))
    }

    @Test
    fun `unverified custom volume preserves case sensitivity across routes and folder boundaries`() {
        val safUpper = CanonicalMediaIdentity.fileIdentityOf(
            "content://com.android.externalstorage.documents/document/CustomVol%3ABooks%2FReadMe.epub"
        )
        val safLower = CanonicalMediaIdentity.fileIdentityOf(
            "content://com.android.externalstorage.documents/document/CustomVol%3ABooks%2Freadme.epub"
        )
        val rawUpper = CanonicalMediaIdentity.fileIdentityOf("/mnt/CustomVol/Books/ReadMe.epub")
        val msLowerFolder = CanonicalMediaIdentity.fromMediaStore("CustomVol", "books/", "ReadMe.epub")

        assertEquals("CustomVol:Books/ReadMe.epub", safUpper)
        assertEquals(safUpper, rawUpper)
        assertNotEquals(safUpper, safLower)
        assertNotEquals(safUpper, msLowerFolder)
        assertTrue(CanonicalMediaIdentity.isWithinFolderBoundary("CustomVol:Books/ReadMe.epub", "CustomVol:Books"))
        assertFalse(CanonicalMediaIdentity.isWithinFolderBoundary("CustomVol:books/ReadMe.epub", "CustomVol:Books"))
    }

    @Test
    fun `groupingKey keeps unknown identities isolated by exact URI`() {
        assertEquals(
            "uri:content://media/external/audio/media/1",
            CanonicalMediaIdentity.groupingKey(null, "content://media/external/audio/media/1")
        )
        assertNotEquals(
            CanonicalMediaIdentity.groupingKey(null, "content://media/external/audio/media/1"),
            CanonicalMediaIdentity.groupingKey(null, "content://media/external/audio/media/2")
        )
        assertEquals(
            "primary:audiobooks/book.m4b",
            CanonicalMediaIdentity.groupingKey("primary:audiobooks/book.m4b", "content://media/external/audio/media/1")
        )
    }

    @Test
    fun `canSoftHideAutomaticAudiobookAlias rejects LEGACY_UNKNOWN even with zero progress`() {
        val key = "primary:audiobooks/book.m4b"
        // Allowed: both AUTO_SCAN, identical canonical key, zero progress, unlinked, no map.
        assertTrue(
            CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                candidateProvenance = MediaProvenance.AUTO_SCAN.name,
                candidateIntentionalDuplicate = false,
                candidateCanonicalKey = key,
                candidateLastPositionMs = 0L,
                candidateIsFinished = false,
                candidateSourceEpubKey = null,
                candidateSyncJsonPath = null,
                candidateEpubLinkState = EpubLinkState.UNSET.name,
                existingProvenance = MediaProvenance.AUTO_SCAN.name,
                existingCanonicalKey = key
            )
        )
        // Rejected: LEGACY_UNKNOWN candidate (even at 0 progress).
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                candidateProvenance = MediaProvenance.LEGACY_UNKNOWN.name,
                candidateIntentionalDuplicate = false,
                candidateCanonicalKey = key,
                candidateLastPositionMs = 0L,
                candidateIsFinished = false,
                candidateSourceEpubKey = null,
                candidateSyncJsonPath = null,
                candidateEpubLinkState = EpubLinkState.UNSET.name,
                existingProvenance = MediaProvenance.AUTO_SCAN.name,
                existingCanonicalKey = key
            )
        )
        // Rejected: LEGACY_UNKNOWN existing row.
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                candidateProvenance = MediaProvenance.AUTO_SCAN.name,
                candidateIntentionalDuplicate = false,
                candidateCanonicalKey = key,
                candidateLastPositionMs = 0L,
                candidateIsFinished = false,
                candidateSourceEpubKey = null,
                candidateSyncJsonPath = null,
                candidateEpubLinkState = EpubLinkState.UNSET.name,
                existingProvenance = MediaProvenance.LEGACY_UNKNOWN.name,
                existingCanonicalKey = key
            )
        )
        // Rejected: manual, export, intentional duplicate, played, finished, linked, map-bearing, explicit unlink.
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                MediaProvenance.MANUAL_FILE.name, false, key, 0L, false, null, null, EpubLinkState.UNSET.name,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                MediaProvenance.EXPORT.name, false, key, 0L, false, null, null, EpubLinkState.UNSET.name,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                MediaProvenance.AUTO_SCAN.name, true, key, 0L, false, null, null, EpubLinkState.UNSET.name,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                MediaProvenance.AUTO_SCAN.name, false, key, 100L, false, null, null, EpubLinkState.UNSET.name,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                MediaProvenance.AUTO_SCAN.name, false, key, 0L, true, null, null, EpubLinkState.UNSET.name,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                MediaProvenance.AUTO_SCAN.name, false, key, 0L, false, "file:///book.epub", null, EpubLinkState.LINKED_LOCAL.name,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                MediaProvenance.AUTO_SCAN.name, false, key, 0L, false, null, "/tmp/sync_map.json", EpubLinkState.UNSET.name,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticAudiobookAlias(
                MediaProvenance.AUTO_SCAN.name, false, key, 0L, false, null, null, EpubLinkState.EXPLICIT_UNLINKED.name,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
    }

    @Test
    fun `canSoftHideAutomaticBookAlias rejects LEGACY_UNKNOWN, intentional duplicates, and annotated rows`() {
        val key = "primary:books/dune.epub"
        assertTrue(
            CanonicalMediaIdentity.canSoftHideAutomaticBookAlias(
                candidateProvenance = MediaProvenance.AUTO_SCAN.name,
                candidateIntentionalDuplicate = false,
                candidateCanonicalKey = key,
                candidateProgressPercent = 0f,
                candidateLastOpenedAt = 0L,
                candidateIsFinished = false,
                candidateHasAnnotationsOrRules = false,
                existingProvenance = MediaProvenance.AUTO_SCAN.name,
                existingCanonicalKey = key
            )
        )
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticBookAlias(
                MediaProvenance.LEGACY_UNKNOWN.name, false, key, 0f, 0L, false, false,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticBookAlias(
                MediaProvenance.AUTO_SCAN.name, true, key, 0f, 0L, false, false,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticBookAlias(
                MediaProvenance.AUTO_SCAN.name, false, key, 0f, 0L, false, true,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
        assertFalse(
            CanonicalMediaIdentity.canSoftHideAutomaticBookAlias(
                MediaProvenance.AUTO_SCAN.name, false, key, 0.1f, 0L, false, false,
                MediaProvenance.AUTO_SCAN.name, key
            )
        )
    }
}
