package com.example.export

import com.example.data.db.AudiobookEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class M4bBuilderDraftTest {

    private fun linkedEntity(
        id: Long = 42L,
        title: String = "Linked Book Vol 2",
        fileUri: String = "content://tree/primary%3AAudiobooks%2FVol2",
        sourceEpubKey: String? = "content://docs/book.epub",
        chapterOffset: Int = 15
    ) = AudiobookEntity(
        id = id,
        fileUri = fileUri,
        title = title,
        author = "Original Author",
        narrator = "Original Narrator",
        year = "2024",
        genre = "Audiobook",
        coverPath = "/data/covers/vol2.jpg",
        sourceEpubKey = sourceEpubKey,
        sourceEpubIsDirect = false,
        chapterOffset = chapterOffset,
        folderUri = fileUri,
        isDirectPath = false,
        isFolderAudiobook = true,
        chapterCount = 3
    )

    private fun sampleChapters(offset: Int = 0, count: Int = 3) = (0 until count).map { i ->
        M4bCompileChapterItem(
            chapterIndex = offset + i,
            title = "Chapter ${offset + i + 1}",
            fileName = "ch_${offset + i + 1}.mp3",
            uriString = "content://audio/${offset + i}",
            isDirectPath = false,
            durationMs = 120_000L,
            isSelected = true
        )
    }

    @Test
    fun linkedAudiobook_preservesIdentityOffsetsEditsAndMetadata() {
        val entity = linkedEntity(id = 99L, chapterOffset = 20)
        var state = M4bBuilderDraftState(
            step = 4,
            sourceKind = M4bSourceKind.LINKED_AUDIOBOOK,
            sourceAudiobookId = entity.id,
            sourceAudiobookFileUri = entity.fileUri,
            sourceAudiobookTitle = entity.title,
            sourceAudiobook = entity,
            sourceCoverPath = entity.coverPath,
            chapters = sampleChapters(offset = 20, count = 3),
            bookTitle = "Edited Title",
            author = "Edited Author",
            narrator = "Edited Narrator",
            year = "2026",
            coverMode = M4bCoverMode.ORIGINAL,
            destFolderUri = entity.folderUri.orEmpty(),
            destIsDirect = false,
            destDisplayLabel = "Vol 2",
            deleteSourceMp3s = false
        )

        // Edit order, rename, and deselect one chapter.
        state = state.copy(
            chapters = M4bBuilderDraftLogic.moveChapter(state.chapters, 2, 0)
        )
        state = state.copy(
            chapters = M4bBuilderDraftLogic.renameChapter(state.chapters, 0, "Custom Finale")
        )
        state = state.copy(
            chapters = M4bBuilderDraftLogic.toggleChapter(state.chapters, 1)
        )

        val request = M4bBuilderDraftLogic.assembleCompileRequest(state, resolvedSource = entity)
        assertNotNull(request)
        request!!
        assertEquals(99L, request.sourceAudiobook?.id)
        assertEquals(entity.sourceEpubKey, request.sourceAudiobook?.sourceEpubKey)
        assertEquals(20, request.sourceAudiobook?.chapterOffset)
        assertEquals("Edited Title", request.metadata.title)
        assertEquals("Edited Author", request.metadata.author)
        assertEquals("Edited Narrator", request.metadata.narrator)
        assertEquals("2026", request.metadata.year)
        assertEquals(true, request.metadata.includeCover)
        assertNull(request.metadata.coverOverrideUri)
        assertEquals(entity.coverPath, request.coverPath)
        assertFalse(request.deleteSourceMp3s)
        assertTrue(request.metadata.keepMp3Files)

        // Exact order and non-zero chapter indices preserved.
        assertEquals(listOf(22, 21), request.chapters.map { it.chapterIndex })
        assertEquals(listOf("Custom Finale", "Chapter 22"), request.chapters.map { it.title })
    }

    @Test
    fun missingOrMismatchedLinkedSource_blocksSubmitAndRefusesRawFallback() {
        val entity = linkedEntity(id = 7L)
        val stateMissing = M4bBuilderDraftState(
            step = 4,
            sourceKind = M4bSourceKind.LINKED_AUDIOBOOK,
            sourceAudiobookId = 7L,
            sourceAudiobookFileUri = entity.fileUri,
            sourceAudiobook = null,
            sourceValidationError = "The original library audiobook (ID 7) is no longer in your library.",
            chapters = sampleChapters(),
            destFolderUri = "content://out",
            deleteSourceMp3s = true
        )

        val eligibility = M4bBuilderDraftLogic.validateSubmitEligibility(stateMissing, isCompileRunning = false)
        assertFalse(eligibility.canBuild)
        assertFalse(eligibility.canDeleteSources)
        assertNotNull(eligibility.blockingReason)
        assertNull(M4bBuilderDraftLogic.assembleCompileRequest(stateMissing, resolvedSource = null))

        // Different entity with same title must NEVER substitute for ID 7.
        val impostor = linkedEntity(id = 8L, title = entity.title)
        assertNull(M4bBuilderDraftLogic.assembleCompileRequest(stateMissing.copy(sourceValidationError = null), resolvedSource = impostor))
    }

    @Test
    fun rawPickedFilesAndFolder_neverInventSourceAudiobookLinkage() {
        val filesState = M4bBuilderDraftState(
            step = 4,
            sourceKind = M4bSourceKind.RAW_PICKED_FILES,
            sourceAudiobookId = null,
            sourceAudiobook = linkedEntity(id = 999L), // Even if passed erroneously, must stay null!
            chapters = sampleChapters(),
            bookTitle = "Loose MP3s",
            destFolderUri = "content://out"
        )
        val filesReq = M4bBuilderDraftLogic.assembleCompileRequest(filesState)
        assertNotNull(filesReq)
        assertNull(filesReq!!.sourceAudiobook)

        val folderState = filesState.copy(sourceKind = M4bSourceKind.RAW_SAF_FOLDER)
        val folderReq = M4bBuilderDraftLogic.assembleCompileRequest(folderState)
        assertNotNull(folderReq)
        assertNull(folderReq!!.sourceAudiobook)
    }

    @Test
    fun coverModes_handleCustomNoCoverAndUnreadableCustomCover() {
        val base = M4bBuilderDraftState(
            step = 4,
            sourceKind = M4bSourceKind.RAW_PICKED_FILES,
            sourceCoverPath = "/data/covers/original.jpg",
            chapters = sampleChapters(),
            destFolderUri = "content://out"
        )

        // NONE mode disables cover cleanly.
        val noCover = M4bBuilderDraftLogic.assembleCompileRequest(base.copy(coverMode = M4bCoverMode.NONE))
        assertNotNull(noCover)
        assertFalse(noCover!!.metadata.includeCover)
        assertNull(noCover.metadata.coverOverrideUri)

        // CUSTOM mode with temp path includes override URI.
        val customOk = M4bBuilderDraftLogic.assembleCompileRequest(
            state = base.copy(coverMode = M4bCoverMode.CUSTOM, customCoverTempPath = "/tmp/cover.img"),
            coverOverrideUriString = "file:///tmp/cover.img"
        )
        assertNotNull(customOk)
        assertTrue(customOk!!.metadata.includeCover)
        assertEquals("file:///tmp/cover.img", customOk.metadata.coverOverrideUri)

        // CUSTOM mode missing temp path blocks build rather than silently falling back.
        val customMissing = base.copy(coverMode = M4bCoverMode.CUSTOM, customCoverTempPath = null)
        assertFalse(M4bBuilderDraftLogic.validateSubmitEligibility(customMissing, isCompileRunning = false).canBuild)
        assertNull(M4bBuilderDraftLogic.assembleCompileRequest(customMissing, coverOverrideUriString = null))
    }

    @Test
    fun largeChapterList_fiveThousandEntries_editsAndAssemblesCleanly() {
        val large = (0 until 5_000).map { i ->
            M4bCompileChapterItem(
                chapterIndex = i,
                title = "Track $i",
                fileName = "track_$i.mp3",
                uriString = "content://audio/$i",
                isDirectPath = false,
                durationMs = 30_000L,
                isSelected = true
            )
        }
        val state = M4bBuilderDraftState(
            step = 4,
            sourceKind = M4bSourceKind.RAW_SAF_FOLDER,
            chapters = M4bBuilderDraftLogic.renameChapter(
                M4bBuilderDraftLogic.moveChapter(large, 4_999, 0),
                0,
                "Moved Last"
            ),
            bookTitle = "Massive Book",
            destFolderUri = "content://out"
        )
        val req = M4bBuilderDraftLogic.assembleCompileRequest(state)
        assertNotNull(req)
        assertEquals(5_000, req!!.chapters.size)
        assertEquals(4_999, req.chapters.first().chapterIndex)
        assertEquals("Moved Last", req.chapters.first().title)
    }

    @Test
    fun destinationError_blocksBuildAndDisablesDeleteSources() {
        val entity = linkedEntity(id = 12L)
        val state = M4bBuilderDraftState(
            step = 4,
            sourceKind = M4bSourceKind.LINKED_AUDIOBOOK,
            sourceAudiobookId = 12L,
            sourceAudiobookFileUri = entity.fileUri,
            sourceAudiobook = entity,
            chapters = sampleChapters(),
            destFolderUri = "content://revoked",
            destValidationError = "Output folder permission expired.",
            deleteSourceMp3s = true
        )
        val eligibility = M4bBuilderDraftLogic.validateSubmitEligibility(state, isCompileRunning = false)
        assertFalse(eligibility.canBuild)
        assertFalse(eligibility.canDeleteSources)
    }

    @Test
    fun explicitDeleteSource_enabledOnlyWhenSourceAndDestinationValid() {
        val entity = linkedEntity(id = 15L)
        val state = M4bBuilderDraftState(
            step = 4,
            sourceKind = M4bSourceKind.LINKED_AUDIOBOOK,
            sourceAudiobookId = 15L,
            sourceAudiobookFileUri = entity.fileUri,
            sourceAudiobook = entity,
            chapters = sampleChapters(),
            destFolderUri = entity.folderUri.orEmpty(),
            deleteSourceMp3s = true
        )
        val eligibility = M4bBuilderDraftLogic.validateSubmitEligibility(state, isCompileRunning = false)
        assertTrue(eligibility.canBuild)
        assertTrue(eligibility.canDeleteSources)

        val req = M4bBuilderDraftLogic.assembleCompileRequest(state, resolvedSource = entity)
        assertNotNull(req)
        assertTrue(req!!.deleteSourceMp3s)
        assertFalse(req.metadata.keepMp3Files)
    }
}
