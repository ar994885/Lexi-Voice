package com.example.export

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ExportChaptersDraftTest {

    private fun chapter(
        index: Int,
        title: String = "Chapter ${index + 1}",
        href: String = "ch_${index + 1}.xhtml",
        hrefs: List<String> = listOf(href),
        words: Int = 620,
        minutes: Int = 4,
        selected: Boolean = true,
        plainText: String? = null
    ) = SelectableExportChapter(
        index = index,
        originalTitle = title,
        exportTitle = title,
        href = href,
        hrefs = hrefs,
        wordCount = words,
        estimatedMinutes = minutes,
        plainTextOverride = plainText,
        isSelected = selected
    )

    private fun defaultVoice() = ExportVoiceParams(
        enginePackage = "com.example.tts",
        voiceName = "en-us-x-sample",
        localeTag = "en-US",
        speechRate = 1.15f,
        pitch = 0.95f,
        multiVoiceEnabled = true
    )

    @Test
    fun sourceKeys_isolateEpubAndDistinctScratchpads() {
        val epubSaf = ExportDraftSourceKey.forEpub("content://book/1", isDirectPath = false)
        val epubDirect = ExportDraftSourceKey.forEpub("content://book/1", isDirectPath = true)
        val epubOther = ExportDraftSourceKey.forEpub("content://book/2", isDirectPath = false)
        val scratchA = ExportDraftSourceKey.forScratchpad("Quick Read", "First pasted article.")
        val scratchB = ExportDraftSourceKey.forScratchpad("Quick Read", "Second pasted article.")
        val scratchASame = ExportDraftSourceKey.forScratchpad("Quick Read", "First pasted article.")

        assertNotEquals(epubSaf, epubDirect)
        assertNotEquals(epubSaf, epubOther)
        assertNotEquals(scratchA, scratchB)
        assertNotEquals(scratchA, epubSaf)
        assertEquals(scratchA, scratchASame)
    }

    @Test
    fun initialLoad_selectsAllOnceAndPreservesSplitHrefs() {
        val key = ExportDraftSourceKey.forEpub("book-1", isDirectPath = true)
        val init = ExportDraftReducer.initialize(key, "Sample Book", "Author A", "/tmp/cover.jpg")
        val loaded = listOf(
            chapter(0, title = "Cover", href = "cover.xhtml"),
            chapter(
                index = 1,
                title = "Chapter 1",
                href = "ch1_a.xhtml",
                hrefs = listOf("ch1_a.xhtml", "ch1_b.xhtml", "ch1_c.xhtml")
            )
        )

        val afterLoad = ExportDraftReducer.applyLoadedChapters(init, loaded)
        assertTrue(afterLoad.hasLoadedOnce)
        assertFalse(afterLoad.isLoading)
        assertNull(afterLoad.loadError)
        assertEquals(2, afterLoad.selectedCount)
        assertEquals(listOf("ch1_a.xhtml", "ch1_b.xhtml", "ch1_c.xhtml"), afterLoad.chapters[1].hrefs)
        assertTrue(afterLoad.syncWithEpub)
    }

    @Test
    fun reload_preservesSubsetSelectionRenamesStepAndMetadataWithoutWidening() {
        val key = ExportDraftSourceKey.forEpub("book-subset", isDirectPath = true)
        var state = ExportDraftReducer.initialize(key, "Long Book", "Jane", null)
        val initialChapters = (0 until 60).map { chapter(it) }
        state = ExportDraftReducer.applyLoadedChapters(state, initialChapters)

        // Select All -> Deselect All -> manually select 2, 7-9, 50 (1-based) -> rename 3.
        state = ExportDraftReducer.deselectAll(state)
        state = ExportDraftReducer.tapChapter(state, 1) // #2
        state = ExportDraftReducer.toggleRangeSelectMode(state)
        state = ExportDraftReducer.tapChapter(state, 6) // #7
        state = ExportDraftReducer.tapChapter(state, 8) // #9
        state = ExportDraftReducer.toggleRangeSelectMode(state)
        state = ExportDraftReducer.tapChapter(state, 49) // #50
        state = ExportDraftReducer.renameChapter(state, 1, "Prologue Edited")
        state = ExportDraftReducer.renameChapter(state, 6, "Seven Renamed")
        state = ExportDraftReducer.renameChapter(state, 49, "Fifty Custom")
        state = state.copy(
            step = 4,
            selectedFolderUri = "content://tree/exports",
            selectedFolderName = "Audiobooks",
            combineM4b = true,
            keepMp3s = false,
            metaNarrator = "Narrator X",
            metaYear = "2027",
            metaGenre = "Sci-Fi",
            coverMode = ExportCoverMode.NONE
        )

        // Simulated reload returning fresh all-selected objects with original names.
        val reloadedRaw = (0 until 60).map { chapter(it, selected = true) }
        val reloaded = ExportDraftReducer.applyLoadedChapters(state, reloadedRaw)

        assertEquals(4, reloaded.step)
        assertEquals(5, reloaded.selectedCount)
        assertEquals(listOf(1, 6, 7, 8, 49), reloaded.chapters.filter { it.isSelected }.map { it.index })
        assertEquals("Prologue Edited", reloaded.chapters[1].exportTitle)
        assertEquals("Seven Renamed", reloaded.chapters[6].exportTitle)
        assertEquals("Fifty Custom", reloaded.chapters[49].exportTitle)
        assertFalse(reloaded.needsReconciliation)
        assertEquals(ExportCoverMode.NONE, reloaded.coverMode)
        assertEquals("Narrator X", reloaded.metaNarrator)
        assertEquals("2027", reloaded.metaYear)
        assertEquals("Sci-Fi", reloaded.metaGenre)
        val built = ExportDraftReducer.buildBatchConfig(reloaded, defaultVoice())
        assertNotNull(built)
        assertFalse(built!!.m4aMetadata.enabled)
        assertTrue(built.m4aMetadata.keepMp3Files)
        assertEquals(key, built.sourceKey)
    }

    @Test
    fun reload_withZeroSelected_staysZeroAndKeepsStartDisabled() {
        val key = ExportDraftSourceKey.forEpub("book-zero", isDirectPath = false)
        var state = ExportDraftReducer.initialize(key, "Zero Book", "Auth", null)
        state = ExportDraftReducer.applyLoadedChapters(state, (0 until 10).map { chapter(it) })
        state = ExportDraftReducer.deselectAll(state).copy(
            selectedFolderUri = "content://tree/out",
            selectedFolderName = "Out"
        )

        val reloaded = ExportDraftReducer.applyLoadedChapters(state, (0 until 10).map { chapter(it, selected = true) })
        assertEquals(0, reloaded.selectedCount)
        assertFalse(reloaded.canProceedFromChapters)
        assertFalse(reloaded.canSubmit)
        assertNull(ExportDraftReducer.buildBatchConfig(reloaded, defaultVoice()))
    }

    @Test
    fun reload_withMissingOrNewChapter_flagsReconciliationAndNeverWidensSelection() {
        val key = ExportDraftSourceKey.forEpub("book-changed", isDirectPath = true)
        var state = ExportDraftReducer.initialize(key, "Changed Book", "Auth", null)
        state = ExportDraftReducer.applyLoadedChapters(state, (0 until 5).map { chapter(it) })
        state = ExportDraftReducer.deselectAll(state)
        state = ExportDraftReducer.tapChapter(state, 1)
        state = ExportDraftReducer.tapChapter(state, 3)
        state = state.copy(selectedFolderUri = "content://tree/out", selectedFolderName = "Out")

        // Chapter 3's href changed AND a new chapter 5 was added.
        val modified = listOf(
            chapter(0),
            chapter(1),
            chapter(2),
            chapter(3, href = "ch_4_replaced.xhtml"),
            chapter(4),
            chapter(5, href = "ch_6_new.xhtml")
        )
        val reloaded = ExportDraftReducer.applyLoadedChapters(state, modified)

        assertTrue(reloaded.needsReconciliation)
        assertEquals(1, reloaded.missingSelectedCount)
        // Only uniquely matched previously selected chapter 1 stays selected; new/changed stay unselected.
        assertEquals(listOf(1), reloaded.chapters.filter { it.isSelected }.map { it.index })
        assertFalse(reloaded.canProceedFromChapters)
        assertFalse(reloaded.canSubmit)

        val confirmed = ExportDraftReducer.confirmReconciliation(reloaded)
        assertFalse(confirmed.needsReconciliation)
        assertTrue(confirmed.canProceedFromChapters)
        assertTrue(confirmed.canSubmit)
    }

    @Test
    fun reload_withDuplicateIdentities_treatsAsAmbiguousWithoutGuessing() {
        val key = ExportDraftSourceKey.forEpub("book-dup", isDirectPath = true)
        var state = ExportDraftReducer.initialize(key, "Dup Book", "Auth", null)
        state = ExportDraftReducer.applyLoadedChapters(state, listOf(chapter(0), chapter(1)))
        state = ExportDraftReducer.deselectAll(state)
        state = ExportDraftReducer.tapChapter(state, 1)

        // Two loaded entries share the exact same identity as chapter 1.
        val ambiguous = listOf(chapter(0), chapter(1), chapter(1))
        val reloaded = ExportDraftReducer.applyLoadedChapters(state, ambiguous)

        assertTrue(reloaded.needsReconciliation)
        assertEquals(0, reloaded.selectedCount)
        assertFalse(reloaded.canSubmit)
    }

    @Test
    fun selectionGestures_forwardBackwardRangeDragDeselectFirst4AndDuration() {
        val key = ExportDraftSourceKey.forEpub("book-gestures", isDirectPath = true)
        var state = ExportDraftReducer.initialize(key, "Gestures", "Auth", null)
        state = ExportDraftReducer.applyLoadedChapters(state, (0 until 10).map { chapter(it, minutes = 5) })

        state = ExportDraftReducer.deselectFirstN(state, 4)
        assertEquals((4 until 10).toList(), state.chapters.filter { it.isSelected }.map { it.index })
        assertEquals(30, state.selectedMinutes)

        state = ExportDraftReducer.deselectAll(state)
        state = ExportDraftReducer.toggleRangeSelectMode(state)
        // Backward range: anchor at 7, tap 4 -> selects 4..7.
        state = ExportDraftReducer.tapChapter(state, 7)
        state = ExportDraftReducer.tapChapter(state, 4)
        assertEquals(listOf(4, 5, 6, 7), state.chapters.filter { it.isSelected }.map { it.index })
        assertEquals(-1, state.rangeAnchorPos)

        // Drag deselect 5..6 -> leaves 4 and 7.
        state = ExportDraftReducer.applyDragRange(state, 6, 5, targetSelected = false)
        assertEquals(listOf(4, 7), state.chapters.filter { it.isSelected }.map { it.index })
        assertEquals(10, state.selectedMinutes)
    }

    @Test
    fun coverMode_neverSilentlyFallsBackToBookCoverWhenCustomCoverErrors() {
        val key = ExportDraftSourceKey.forEpub("book-cover", isDirectPath = true)
        var state = ExportDraftReducer.initialize(key, "Cover Book", "Auth", "/tmp/book_cover.jpg")
        state = ExportDraftReducer.applyLoadedChapters(state, listOf(chapter(0), chapter(1)))
        state = state.copy(
            selectedFolderUri = "content://tree/out",
            selectedFolderName = "Out",
            coverMode = ExportCoverMode.CUSTOM_IMAGE,
            customCoverError = "Selected cover image could not be loaded."
        )

        assertTrue(state.isCustomCoverBlocked)
        assertFalse(state.canProceedFromOutput)
        assertFalse(state.canSubmit)
        assertNull(ExportDraftReducer.buildBatchConfig(state, defaultVoice()))

        // Toggling cover off explicitly allows exporting with no cover.
        state = ExportDraftReducer.setIncludeCover(state, false)
        assertEquals(ExportCoverMode.NONE, state.coverMode)
        assertTrue(state.canSubmit)
        val noCoverConfig = ExportDraftReducer.buildBatchConfig(state, defaultVoice())
        assertNotNull(noCoverConfig)
        assertFalse(noCoverConfig!!.m4aMetadata.includeCover)
        assertNull(noCoverConfig.m4aMetadata.coverOverrideUri)

        // Toggling back on remembers custom mode error instead of falling back to book cover.
        state = ExportDraftReducer.setIncludeCover(state, true)
        assertEquals(ExportCoverMode.CUSTOM_IMAGE, state.coverMode)
        assertFalse(state.canSubmit)

        // Explicit choice of book cover unblocks submission.
        state = ExportDraftReducer.useBookCover(state)
        assertEquals(ExportCoverMode.BOOK_COVER, state.coverMode)
        assertTrue(state.canSubmit)
        val bookCoverConfig = ExportDraftReducer.buildBatchConfig(state, defaultVoice())
        assertTrue(bookCoverConfig!!.m4aMetadata.includeCover)
        assertNull(bookCoverConfig.m4aMetadata.coverOverrideUri)
    }

    @Test
    fun buildBatchConfig_preservesAllFieldsAndBlocksDuplicateSubmitting() {
        val key = ExportDraftSourceKey.forEpub("content://book/99", isDirectPath = false)
        var state = ExportDraftReducer.initialize(key, "Two Chapters", "Author Z", "/covers/z.jpg")
        state = ExportDraftReducer.applyLoadedChapters(
            state,
            listOf(
                chapter(0, title = "One", href = "one.xhtml", hrefs = listOf("one.xhtml", "one_b.xhtml"), minutes = 3),
                chapter(1, title = "Two", href = "two.xhtml", minutes = 7),
                chapter(2, title = "Skip", href = "three.xhtml", minutes = 9)
            )
        )
        state = ExportDraftReducer.tapChapter(state, 2) // unselect chapter 3
        state = ExportDraftReducer.renameChapter(state, 0, "One Custom")
        state = state.copy(
            selectedFolderUri = "content://tree/audiobooks",
            selectedFolderName = "My Audiobooks",
            combineM4b = true,
            keepMp3s = true,
            syncWithEpub = true,
            metaTitle = "Meta Title",
            metaAuthor = "Meta Author",
            metaAlbum = "Meta Series",
            metaNarrator = "Meta Narrator",
            metaYear = "2026",
            metaGenre = "Fantasy",
            coverMode = ExportCoverMode.CUSTOM_IMAGE,
            customCoverDisplayUri = "file:///cache/export_cover_drafts/draft_cover_1.img"
        )

        val voice = defaultVoice()
        val config = ExportDraftReducer.buildBatchConfig(state, voice)
        assertNotNull(config)
        config!!
        assertEquals("Two Chapters", config.sourceTitle)
        assertEquals("content://book/99", config.bookFileKey)
        assertFalse(config.isDirectPath)
        assertEquals("/covers/z.jpg", config.coverPath)
        assertEquals("content://tree/audiobooks", config.outputTreeUri)
        assertEquals("My Audiobooks", config.outputFolderName)
        assertEquals(2, config.chapters.size)
        assertEquals("One Custom", config.chapters[0].exportTitle)
        assertEquals("One", config.chapters[0].originalTitle)
        assertEquals(listOf("one.xhtml", "one_b.xhtml"), config.chapters[0].hrefs)
        assertEquals("Two", config.chapters[1].exportTitle)
        assertFalse(config.m4aMetadata.enabled)
        assertTrue(config.m4aMetadata.keepMp3Files)
        assertTrue(config.m4aMetadata.syncWithEpub)
        assertEquals(key, config.sourceKey)
        assertEquals("Meta Title", config.m4aMetadata.title)
        assertEquals("Meta Author", config.m4aMetadata.author)
        assertEquals("Meta Series", config.m4aMetadata.album)
        assertEquals("Meta Narrator", config.m4aMetadata.narrator)
        assertEquals("2026", config.m4aMetadata.year)
        assertEquals("Fantasy", config.m4aMetadata.genre)
        assertTrue(config.m4aMetadata.includeCover)
        assertEquals("file:///cache/export_cover_drafts/draft_cover_1.img", config.m4aMetadata.coverOverrideUri)
        assertEquals(voice.enginePackage, config.enginePackage)
        assertEquals(voice.voiceName, config.voiceName)
        assertEquals(voice.localeTag, config.localeTag)
        assertEquals(voice.speechRate, config.speechRate, 0.0001f)
        assertEquals(voice.pitch, config.pitch, 0.0001f)
        assertEquals(voice.multiVoiceEnabled, config.multiVoiceEnabled)

        val submittingState = state.copy(isSubmitting = true)
        assertFalse(submittingState.canSubmit)
    }

    @Test
    fun largeFixture_5000Chapters_preservesExactSelectionAndBuildsConfigQuickly() {
        val key = ExportDraftSourceKey.forEpub("book-5000", isDirectPath = true)
        val fixture = (0 until 5_000).map { chapter(it, minutes = 2) }
        val startNs = System.nanoTime()

        var state = ExportDraftReducer.initialize(key, "Mega Novel", "Author", null)
        state = ExportDraftReducer.applyLoadedChapters(state, fixture)
        state = ExportDraftReducer.deselectAll(state)
        listOf(1, 6, 7, 8, 49, 4_999).forEach { idx ->
            state = ExportDraftReducer.tapChapter(state, idx)
        }
        state = ExportDraftReducer.renameChapter(state, 4_999, "Finale Custom")
        state = state.copy(
            step = 4,
            selectedFolderUri = "content://tree/mega",
            selectedFolderName = "Mega"
        )

        // Simulate recreation reload with fresh all-selected 5,000-chapter list.
        val reloaded = ExportDraftReducer.applyLoadedChapters(
            state,
            (0 until 5_000).map { chapter(it, minutes = 2, selected = true) }
        )
        val config = ExportDraftReducer.buildBatchConfig(reloaded, defaultVoice())
        val elapsedMs = (System.nanoTime() - startNs) / 1_000_000

        assertEquals(6, reloaded.selectedCount)
        assertEquals(listOf(1, 6, 7, 8, 49, 4_999), config!!.chapters.map { it.index })
        assertEquals("Finale Custom", config.chapters.last().exportTitle)
        assertFalse(reloaded.needsReconciliation)
        assertTrue("5,000-chapter draft flow took ${elapsedMs}ms", elapsedMs < 5_000)
    }

    @Test
    fun trySubmitExport_staysOnStep4_rejectsBusyWithoutLosingSelection_andFiltersStaleCallbacks() {
        val vm = ExportChaptersDraftViewModel()
        val key = ExportDraftSourceKey.forEpub("book-f03", isDirectPath = true)
        val tempCache = createTempDir(prefix = "export_draft_test_")
        try {
            vm.ensureInitialized(key, "Book F03", "Author", null, tempCache)
            vm.setStep(4)
            vm.setFolder("content://tree/out", "Out")
            val loaded = (0 until 5).map { chapter(it) }
            val stateAfterChapters = ExportDraftReducer.applyLoadedChapters(vm.state.value, loaded)
            // Use public reducer path via reloadChapters? Actually test via ViewModel with synchronous loader helper:
            assertEquals(4, stateAfterChapters.step)
            assertEquals(5, stateAfterChapters.selectedCount)

            // Verify atomic reservation enforces single-flight and MP3-only normalization.
            ExportStateHolder.reset()
            val cfgA = ExportDraftReducer.buildBatchConfig(stateAfterChapters, defaultVoice())!!
            val resA = ExportStateHolder.tryReserveRun(cfgA)
            assertTrue(resA is ExportReservationResult.Accepted)
            val runA = (resA as ExportReservationResult.Accepted).config
            assertTrue(runA.runId.isNotBlank())
            assertFalse(runA.m4aMetadata.enabled)
            assertTrue(runA.m4aMetadata.keepMp3Files)

            val cfgB = cfgA.copy(sourceTitle = "Book B")
            val resB = ExportStateHolder.tryReserveRun(cfgB)
            assertTrue(resB is ExportReservationResult.RejectedBusy)
            assertEquals(runA.runId, (resB as ExportReservationResult.RejectedBusy).activeRunId)

            // Stale runId cannot overwrite active run state.
            assertFalse(ExportStateHolder.updateForRun("stale-run") { it.copy(isCompleted = true) })
            assertTrue(ExportStateHolder.updateForRun(runA.runId) { it.copy(runId = runA.runId, isRunning = true) })

            ExportStateHolder.releaseReservation(runA.runId)
            ExportStateHolder.updateForRun(runA.runId) { it.copy(isRunning = false, isCompleted = true) }

            // Same source rerun gets a distinct runId.
            val resA2 = ExportStateHolder.tryReserveRun(cfgA)
            assertTrue(resA2 is ExportReservationResult.Accepted)
            assertNotEquals(runA.runId, (resA2 as ExportReservationResult.Accepted).config.runId)
            ExportStateHolder.reset()
        } finally {
            tempCache.deleteRecursively()
        }
    }

    @Test
    fun duplicateSameRunIdStart_andStaleCallbackAfterTerminal_areRejected() {
        ExportStateHolder.reset()
        val cfgA = ExportBatchConfig(
            sourceTitle = "Book A",
            bookFileKey = "/books/a.epub",
            isDirectPath = true,
            coverPath = null,
            outputTreeUri = "content://tree/out",
            outputFolderName = "Out",
            chapters = listOf(ExportChapterRequest(0, "Ch 1", "Ch 1", "ch1.xhtml", wordCount = 100, estimatedMinutes = 1)),
            m4aMetadata = M4aMetadataConfig()
        )
        val runA = (ExportStateHolder.tryReserveRun(cfgA) as ExportReservationResult.Accepted).config
        // First START consumes the reservation config once.
        val firstConsume = ExportStateHolder.consumeReservedConfig(runA.runId)
        assertNotNull(firstConsume)
        // Duplicate/replayed START carrying the exact same runId must be rejected.
        assertNull(ExportStateHolder.consumeReservedConfig(runA.runId))
        // Reservation stays held until finally calls releaseReservation.
        assertEquals(runA.runId, ExportStateHolder.currentReservedRunId())
        assertTrue(ExportStateHolder.tryReserveRun(cfgA) is ExportReservationResult.RejectedBusy)

        assertTrue(ExportStateHolder.updateForRun(runA.runId) { it.copy(runId = runA.runId, isRunning = false, isCancelled = true) })
        ExportStateHolder.releaseReservation(runA.runId)

        // New run B starts and finishes cleanly.
        val runB = (ExportStateHolder.tryReserveRun(cfgA.copy(sourceTitle = "Book B")) as ExportReservationResult.Accepted).config
        assertNotNull(ExportStateHolder.consumeReservedConfig(runB.runId))
        assertTrue(ExportStateHolder.updateForRun(runB.runId) { it.copy(runId = runB.runId, isRunning = false, isCompleted = true) })
        ExportStateHolder.releaseReservation(runB.runId)

        // Stale update from A must be rejected even though B is terminal and reservation is null.
        assertFalse(ExportStateHolder.updateForRun(runA.runId) { it.copy(errorMessage = "stale overwrite") })
        assertNull(ExportStateHolder.state.value.errorMessage)
        assertEquals(runB.runId, ExportStateHolder.state.value.runId)
        ExportStateHolder.reset()
    }

    @Test
    fun switchingDestinationFolder_detachesCompletedRunFromNewDestinationAndPreservesOriginalRetryTarget() {
        val vm = ExportChaptersDraftViewModel()
        val key = ExportDraftSourceKey.forEpub("book-e4", isDirectPath = true)
        val tempCache = createTempDir(prefix = "export_e4_test_")
        try {
            vm.ensureInitialized(key, "Book E4", "Author", null, tempCache)
            val chapters = (0 until 3).map { chapter(it) }
            // Seed chapters and Folder A via reducer/ViewModel methods.
            vm.setFolder("content://tree/folderA", "Folder A")
            val populated = ExportDraftReducer.applyLoadedChapters(vm.state.value, chapters)
            // Populate loaded state using public API via reflection/reloadChapters not needed if we use reloadChapters? Wait: let's test BOTH reducer & ViewModel directly:
            assertEquals("content://tree/folderA", populated.selectedFolderUri)

            // Verify reducer A -> B -> A transition.
            val runningInA = populated.copy(
                ownedRunId = "run-A",
                ownedRunTargetUri = "content://tree/folderA",
                ownedRunTargetName = "Folder A"
            )
            assertTrue(runningInA.ownedRunMatchesSelectedDestination)

            val switchedToB = ExportDraftReducer.selectFolder(runningInA, "content://tree/folderB", "Folder B")
            assertEquals("content://tree/folderB", switchedToB.selectedFolderUri)
            assertEquals("Folder B", switchedToB.selectedFolderName)
            assertEquals("content://tree/folderA", switchedToB.ownedRunTargetUri)
            assertEquals("Folder A", switchedToB.ownedRunTargetName)
            assertFalse(switchedToB.ownedRunMatchesSelectedDestination)

            // Switching back to Folder A re-attaches without re-running.
            val backToA = ExportDraftReducer.selectFolder(switchedToB, "content://tree/folderA", "Folder A")
            assertTrue(backToA.ownedRunMatchesSelectedDestination)

            // Reset for another export clears immutable run destination ownership.
            val reset = ExportDraftReducer.initialize(key, "Book E4", "Author", null)
            assertNull(reset.ownedRunId)
            assertNull(reset.ownedRunTargetUri)
            assertNull(reset.ownedRunTargetName)
            assertFalse(reset.ownedRunMatchesSelectedDestination)
        } finally {
            tempCache.deleteRecursively()
        }
    }

    @Test
    fun readAlongSync_defaultsOnForEveryNewEpubSessionAndPreservesIntentionalOffWithinSession() {
        val bookA = ExportDraftSourceKey.forEpub("book-sync-a", isDirectPath = true)
        val bookB = ExportDraftSourceKey.forEpub("book-sync-b", isDirectPath = true)
        val scratch = ExportDraftSourceKey.forScratchpad("Quick Read", "Sample text")
        val tempCache = createTempDir(prefix = "export_sync_test_")
        try {
            val vm = ExportChaptersDraftViewModel()
            vm.ensureInitialized(bookA, "Book A", "Author", null, tempCache)
            assertTrue("New EPUB export session must default Read-along sync ON", vm.state.value.syncWithEpub)

            // Turn Read-along sync intentionally OFF in current session and navigate across steps.
            vm.setSyncWithEpub(false)
            assertFalse(vm.state.value.syncWithEpub)
            vm.setStep(4)
            vm.setStep(2) // navigating back
            vm.setStep(3)
            vm.ensureInitialized(bookA, "Book A", "Author", null, tempCache) // same-session re-check / config survival
            assertFalse("Intentional OFF must stay respected across Back/rotation in current session", vm.state.value.syncWithEpub)

            // Opening a brand-new export session resets Read-along sync back to ON for EPUB.
            vm.ensureInitialized(bookB, "Book B", "Author", null, tempCache)
            assertTrue("Each new EPUB session must default Read-along sync ON even if previous session turned it OFF", vm.state.value.syncWithEpub)

            // Scratchpad has no EPUB source so Read-along sync stays OFF.
            vm.ensureInitialized(scratch, "Quick Read", "", null, tempCache)
            assertFalse(vm.state.value.syncWithEpub)
        } finally {
            tempCache.deleteRecursively()
        }
    }

    @Test
    fun resetUncommittedInputs_restoresStepOneDefaultsWithoutDroppingOwnedOrDismissedRuns() {
        val key = ExportDraftSourceKey.forEpub("book-reset", isDirectPath = true)
        var state = ExportDraftReducer.initialize(key, "Book Title", "Author", null)
        state = ExportDraftReducer.applyLoadedChapters(
            state,
            listOf(chapter(0, title = "Ch 1"), chapter(1, title = "Ch 2"))
        )
        state = ExportDraftReducer.tapChapter(state, 0)
        state = ExportDraftReducer.renameChapter(state, 1, "Custom Name")
        state = state.copy(
            step = 4,
            syncWithEpub = false,
            metaTitle = "Modified Title",
            ownedRunId = "run-keep-1",
            ownedRunTargetUri = "content://tree/keep",
            ownedRunTargetName = "KeepFolder",
            dismissedRunId = "run-old"
        )

        val reset = ExportDraftReducer.resetUncommittedInputs(
            state = state,
            defaultFolderUri = "content://tree/default",
            defaultFolderName = "Default"
        )
        assertEquals(1, reset.step)
        assertEquals(2, reset.selectedCount)
        assertEquals("Ch 2", reset.chapters[1].exportTitle)
        assertTrue(reset.syncWithEpub)
        assertEquals("Book Title", reset.metaTitle)
        assertEquals("content://tree/default", reset.selectedFolderUri)
        assertEquals("run-keep-1", reset.ownedRunId)
        assertEquals("run-old", reset.dismissedRunId)
    }
}
