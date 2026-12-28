package com.example.audiobook

import com.example.data.db.AudiobookEntity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AudioExclusionMatcherTest {

    @Test
    fun `recursive canonical exclusion matches nested files across direct, SAF, and MediaStore routes`() {
        val rules = listOf(
            AudioExclusionMatcher.ExclusionRule(
                canonicalFolderKey = CanonicalMediaIdentity.folderIdentityOf(
                    "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks%2FMusic"
                ),
                rawUriOrPath = "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks%2FMusic"
            )
        )

        // Direct path (exact & nested).
        assertTrue(
            AudioExclusionMatcher.isExcluded(
                null,
                "/storage/emulated/0/Audiobooks/Music",
                rules
            )
        )
        assertTrue(
            AudioExclusionMatcher.isExcluded(
                null,
                "/storage/emulated/0/Audiobooks/Music/Album 1/01.mp3",
                rules
            )
        )
        // MediaStore canonical key.
        assertTrue(
            AudioExclusionMatcher.isExcluded(
                CanonicalMediaIdentity.fromMediaStore("external_primary", "Audiobooks/Music/Album 1/", "01.m4b"),
                "content://media/external/audio/media/42",
                rules
            )
        )
        // SAF nested document URI.
        assertTrue(
            AudioExclusionMatcher.isExcluded(
                null,
                "content://com.android.externalstorage.documents/tree/primary%3AAudiobooks/document/primary%3AAudiobooks%2FMusic%2FTrack.m4b",
                rules
            )
        )
    }

    @Test
    fun `sibling directories and different volumes are never excluded`() {
        val rules = listOf(
            AudioExclusionMatcher.ExclusionRule(
                canonicalFolderKey = "primary:audiobooks/music",
                rawUriOrPath = "/storage/emulated/0/Audiobooks/Music"
            )
        )

        assertFalse(
            AudioExclusionMatcher.isExcluded(
                null,
                "/storage/emulated/0/Audiobooks/Musicology/Chapter 1.m4b",
                rules
            )
        )
        assertFalse(
            AudioExclusionMatcher.isExcluded(
                null,
                "/storage/0000-0000/Audiobooks/Music/Track.m4b",
                rules
            )
        )
        assertFalse(
            AudioExclusionMatcher.isExcluded(
                CanonicalMediaIdentity.fromMediaStore("0000-0000", "Audiobooks/Music/", "Track.m4b"),
                "content://media/external/audio/media/99",
                rules
            )
        )
    }

    @Test
    fun `volume root exclusion is root-safe and unverified volumes preserve case`() {
        val rootRule = listOf(
            AudioExclusionMatcher.ExclusionRule(
                canonicalFolderKey = "primary:",
                rawUriOrPath = "content://com.android.externalstorage.documents/tree/primary%3A"
            )
        )
        assertTrue(AudioExclusionMatcher.isExcluded("primary:music/01.mp3", "/sdcard/Music/01.mp3", rootRule))
        assertFalse(AudioExclusionMatcher.isExcluded("0000-0000:music/01.mp3", "/storage/0000-0000/Music/01.mp3", rootRule))

        val customCaseRule = listOf(
            AudioExclusionMatcher.ExclusionRule(
                canonicalFolderKey = CanonicalMediaIdentity.folderIdentityOf("/mnt/CustomVol/Music"),
                rawUriOrPath = "/mnt/CustomVol/Music"
            )
        )
        assertTrue(AudioExclusionMatcher.isExcluded(null, "/mnt/CustomVol/Music/Track.m4b", customCaseRule))
        assertFalse(AudioExclusionMatcher.isExcluded(null, "/mnt/CustomVol/music/Track.m4b", customCaseRule))
    }

    @Test
    fun `opaque URIs never match by loose folder name and match strictly only by URI boundary`() {
        val canonicalRule = listOf(
            AudioExclusionMatcher.ExclusionRule(
                canonicalFolderKey = "primary:music",
                rawUriOrPath = "/storage/emulated/0/Music"
            )
        )
        // Opaque MediaStore URI with no volume/relativePath must NOT be falsely matched.
        assertFalse(
            AudioExclusionMatcher.isExcluded(null, "content://media/external/audio/media/12", canonicalRule)
        )

        val opaqueRule = listOf(
            AudioExclusionMatcher.ExclusionRule(
                canonicalFolderKey = null,
                rawUriOrPath = "content://com.example.opaque/tree/abc"
            )
        )
        assertTrue(AudioExclusionMatcher.isExcluded(null, "content://com.example.opaque/tree/abc", opaqueRule))
        assertTrue(AudioExclusionMatcher.isExcluded(null, "content://com.example.opaque/tree/abc/sub", opaqueRule))
        assertFalse(AudioExclusionMatcher.isExcluded(null, "content://com.example.opaque/tree/abcd/sub", opaqueRule))
    }

    @Test
    fun `canHideExistingRowOnExclusion protects manual, export, legacy, linked, played, and finished rows`() {
        val base = AudiobookEntity(
            fileUri = "/storage/emulated/0/Audiobooks/Music/Track.m4b",
            isDirectPath = true,
            title = "Track",
            author = "Author",
            provenance = MediaProvenance.AUTO_SCAN.name
        )
        assertTrue(AudioExclusionMatcher.canHideExistingRowOnExclusion(base))

        assertFalse(AudioExclusionMatcher.canHideExistingRowOnExclusion(base.copy(provenance = MediaProvenance.MANUAL_FILE.name)))
        assertFalse(AudioExclusionMatcher.canHideExistingRowOnExclusion(base.copy(provenance = MediaProvenance.MANUAL_FOLDER.name)))
        assertFalse(AudioExclusionMatcher.canHideExistingRowOnExclusion(base.copy(provenance = MediaProvenance.EXPORT.name)))
        assertFalse(AudioExclusionMatcher.canHideExistingRowOnExclusion(base.copy(provenance = MediaProvenance.LEGACY_UNKNOWN.name)))
        assertFalse(AudioExclusionMatcher.canHideExistingRowOnExclusion(base.copy(lastPositionMs = 5_000L)))
        assertFalse(AudioExclusionMatcher.canHideExistingRowOnExclusion(base.copy(isFinished = true)))
        assertFalse(AudioExclusionMatcher.canHideExistingRowOnExclusion(base.copy(sourceEpubKey = "file:///book.epub")))
        assertFalse(AudioExclusionMatcher.canHideExistingRowOnExclusion(base.copy(syncJsonPath = "/tmp/sync_map.json")))
        assertFalse(AudioExclusionMatcher.canHideExistingRowOnExclusion(base.copy(epubLinkState = EpubLinkState.EXPLICIT_UNLINKED.name)))
        assertFalse(AudioExclusionMatcher.canHideExistingRowOnExclusion(base.copy(epubLinkState = EpubLinkState.LINKED_LOCAL.name)))
        assertFalse(AudioExclusionMatcher.canHideExistingRowOnExclusion(base.copy(isIntentionalDuplicate = true)))
    }

    @Test
    fun `raw filesystem paths never percent-decode while file URIs decode once`() {
        val rawPercentRule = listOf(
            AudioExclusionMatcher.ExclusionRule(
                canonicalFolderKey = null,
                rawUriOrPath = "/data/custom/100%20Pure+Audio"
            )
        )
        assertTrue(AudioExclusionMatcher.isExcluded(null, "/data/custom/100%20Pure+Audio/Track.m4b", rawPercentRule))
        assertFalse(AudioExclusionMatcher.isExcluded(null, "/data/custom/100 Pure+Audio/Track.m4b", rawPercentRule))
        assertFalse(AudioExclusionMatcher.isExcluded(null, "/data/custom/100%20Pure Audio/Track.m4b", rawPercentRule))
        assertTrue(AudioExclusionMatcher.isExcluded(null, "file:///data/custom/100%2520Pure+Audio/Track.m4b", rawPercentRule))
    }
}
