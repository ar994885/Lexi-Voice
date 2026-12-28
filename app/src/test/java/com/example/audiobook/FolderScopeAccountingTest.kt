package com.example.audiobook

import com.example.data.db.AudiobookEntity
import com.example.data.db.BookEntity
import com.example.data.db.FolderScopeEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class FolderScopeAccountingTest {

    private fun book(
        id: Long,
        fileKey: String,
        folderKey: String,
        canonicalFileKey: String?,
        canonicalFolderKey: String?,
        isDirectPath: Boolean = true,
        isAliasHidden: Boolean = false
    ) = BookEntity(
        id = id,
        fileKey = fileKey,
        folderKey = folderKey,
        isDirectPath = isDirectPath,
        title = "Book $id",
        author = "Author",
        canonicalFileKey = canonicalFileKey,
        canonicalFolderKey = canonicalFolderKey,
        isAliasHidden = isAliasHidden
    )

    private fun audiobook(
        id: Long,
        fileUri: String,
        folderUri: String?,
        isFolderAudiobook: Boolean,
        canonicalFileKey: String?,
        canonicalFolderKey: String?,
        chapterCount: Int = 1,
        isAliasHidden: Boolean = false
    ) = AudiobookEntity(
        id = id,
        title = "Audio $id",
        author = "Author",
        fileUri = fileUri,
        durationMs = 60_000L,
        isFolderAudiobook = isFolderAudiobook,
        folderUri = folderUri,
        canonicalFileKey = canonicalFileKey,
        canonicalFolderKey = canonicalFolderKey,
        chapterCount = chapterCount,
        isDirectPath = !fileUri.removePrefix("folder://").startsWith("content://"),
        isAliasHidden = isAliasHidden
    )

    @Test
    fun `shared physical folder counts EPUB books only and grouped 30-track MP3 folder as 1 audiobook`() {
        val sharedPath = "/storage/emulated/0/Media/Shared"
        val sharedCanonical = "primary:media/shared"
        val epubScope = FolderScopeEntity(
            id = 1L,
            canonicalFolderKey = sharedCanonical,
            rawUriOrPath = sharedPath,
            scope = FolderScopeType.EPUB_WATCH.name,
            displayName = "Shared",
            isDirectPath = true,
            provenance = "USER_ADDED"
        )
        val audioScope = epubScope.copy(
            id = 2L,
            scope = FolderScopeType.AUDIO_WATCH.name
        )

        val epubGroup = FolderScopeAccounting.groupScopes(listOf(epubScope)).single()
        val audioGroup = FolderScopeAccounting.groupScopes(listOf(audioScope)).single()

        val books = listOf(
            book(1, "$sharedPath/a.epub", sharedPath, "$sharedCanonical/a.epub", sharedCanonical),
            book(2, "$sharedPath/sub/b.epub", "$sharedPath/sub", "$sharedCanonical/sub/b.epub", "$sharedCanonical/sub"),
            // Hidden alias must NOT double-count.
            book(3, "content://saf/a.epub", "content://saf", "$sharedCanonical/a.epub", sharedCanonical, isDirectPath = false, isAliasHidden = true),
            // Different folder with overlapping prefix must NOT match.
            book(4, "/storage/emulated/0/Media/Shared2/c.epub", "/storage/emulated/0/Media/Shared2", "primary:media/shared2/c.epub", "primary:media/shared2")
        )

        val audiobooks = listOf(
            // 1 standalone M4B.
            audiobook(
                id = 10,
                fileUri = "$sharedPath/single.m4b",
                folderUri = sharedPath,
                isFolderAudiobook = false,
                canonicalFileKey = "$sharedCanonical/single.m4b",
                canonicalFolderKey = sharedCanonical
            ),
            // 1 grouped 30-chapter MP3 folder -> MUST count as 1 audiobook, NOT 30.
            audiobook(
                id = 11,
                fileUri = "folder://$sharedPath/mp3_book",
                folderUri = "$sharedPath/mp3_book",
                isFolderAudiobook = true,
                canonicalFileKey = null,
                canonicalFolderKey = "$sharedCanonical/mp3_book",
                chapterCount = 30
            ),
            // Hidden duplicate alias of the same grouped MP3 folder -> MUST NOT count.
            audiobook(
                id = 12,
                fileUri = "folder://content://com.android.externalstorage.documents/tree/primary%3AMedia%2FShared%2Fmp3_book",
                folderUri = "content://com.android.externalstorage.documents/tree/primary%3AMedia%2FShared%2Fmp3_book",
                isFolderAudiobook = true,
                canonicalFileKey = null,
                canonicalFolderKey = "$sharedCanonical/mp3_book",
                chapterCount = 30,
                isAliasHidden = true
            ),
            // Sibling prefix folder must NOT match.
            audiobook(
                id = 13,
                fileUri = "/storage/emulated/0/Media/Shared2/other.m4b",
                folderUri = "/storage/emulated/0/Media/Shared2",
                isFolderAudiobook = false,
                canonicalFileKey = "primary:media/shared2/other.m4b",
                canonicalFolderKey = "primary:media/shared2"
            )
        )

        assertEquals(2, FolderScopeAccounting.countDistinctBooksInGroup(books, epubGroup))
        assertEquals(2, FolderScopeAccounting.countDistinctAudiobooksInGroup(audiobooks, audioGroup))
    }

    @Test
    fun `SAF and direct path aliases collapse inside one scope while different volumes stay separate`() {
        val safPrimary = FolderScopeEntity(
            id = 1L,
            canonicalFolderKey = "primary:books",
            rawUriOrPath = "content://com.android.externalstorage.documents/tree/primary%3ABooks",
            scope = FolderScopeType.EPUB_WATCH.name,
            displayName = "Books",
            isDirectPath = false,
            provenance = "USER_ADDED"
        )
        val directPrimary = FolderScopeEntity(
            id = 2L,
            canonicalFolderKey = "primary:books",
            rawUriOrPath = "/storage/emulated/0/Books",
            scope = FolderScopeType.EPUB_WATCH.name,
            displayName = "Books",
            isDirectPath = true,
            provenance = "USER_ADDED"
        )
        val safSdCard = FolderScopeEntity(
            id = 3L,
            canonicalFolderKey = "0000-0000:Books",
            rawUriOrPath = "content://com.android.externalstorage.documents/tree/0000-0000%3ABooks",
            scope = FolderScopeType.EPUB_WATCH.name,
            displayName = "Books",
            isDirectPath = false,
            provenance = "USER_ADDED"
        )

        val groups = FolderScopeAccounting.groupScopes(listOf(safPrimary, directPrimary, safSdCard))
        assertEquals(2, groups.size)

        val primaryGroup = groups.first { it.canonicalFolderKey == "primary:books" }
        val sdGroup = groups.first { it.canonicalFolderKey == "0000-0000:Books" }

        assertTrue(primaryGroup.isDuplicateRoute)
        assertEquals(2, primaryGroup.members.size)
        assertFalse(primaryGroup.isDirectPath)

        assertFalse(sdGroup.isDuplicateRoute)
        assertEquals(1, sdGroup.members.size)
    }

    @Test
    fun `raw opaque paths containing literal percent20 never collapse with space paths`() {
        val rawPercent = FolderScopeEntity(
            id = 10L,
            canonicalFolderKey = null,
            rawUriOrPath = "/data/custom/100%20Books",
            scope = FolderScopeType.EPUB_WATCH.name,
            displayName = "100%20Books",
            isDirectPath = true,
            provenance = "USER_ADDED"
        )
        val rawSpace = FolderScopeEntity(
            id = 11L,
            canonicalFolderKey = null,
            rawUriOrPath = "/data/custom/100 Books",
            scope = FolderScopeType.EPUB_WATCH.name,
            displayName = "100 Books",
            isDirectPath = true,
            provenance = "USER_ADDED"
        )
        val groups = FolderScopeAccounting.groupScopes(listOf(rawPercent, rawSpace))
        assertEquals(2, groups.size)
    }
}
