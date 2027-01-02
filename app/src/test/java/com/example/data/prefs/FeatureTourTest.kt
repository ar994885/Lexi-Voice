package com.example.data.prefs

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class FeatureTourTest {

    @Test
    fun allFourFeatures_startUncompletedAndShareSingleStatePerFeature() {
        val fresh = FeatureTourState()
        assertEquals(4, FeatureTourId.entries.size)
        FeatureTourId.entries.forEach { id ->
            assertFalse(fresh.isCompleted(id))
            assertTrue(fresh.shouldShowOnOpen(id))
        }

        val afterExportAudio = fresh.markCompleted(FeatureTourId.EXPORT_AUDIO)
        assertTrue(afterExportAudio.isCompleted(FeatureTourId.EXPORT_AUDIO))
        assertFalse(afterExportAudio.shouldShowOnOpen(FeatureTourId.EXPORT_AUDIO))
        assertTrue(afterExportAudio.shouldShowOnOpen(FeatureTourId.EXPORT_EPUB))
        assertTrue(afterExportAudio.shouldShowOnOpen(FeatureTourId.EDIT_TERMS))
        assertTrue(afterExportAudio.shouldShowOnOpen(FeatureTourId.PRONUNCIATION_RULES))
    }

    @Test
    fun encodeDecode_roundTripsHandlesCorruptJsonAndPreservesUnknownKeys() {
        val original = FeatureTourState()
            .markCompleted(FeatureTourId.EXPORT_AUDIO, version = 1)
            .markCompleted(FeatureTourId.PRONUNCIATION_RULES, version = 2)

        val decoded = FeatureTourState.decode(original.encode())
        assertEquals(original, decoded)
        assertFalse(decoded.isCompleted(FeatureTourId.EXPORT_AUDIO, currentVersion = FEATURE_TOUR_SCHEMA_VERSION))
        assertTrue(decoded.isCompleted(FeatureTourId.PRONUNCIATION_RULES, currentVersion = 2))
        assertFalse(decoded.isCompleted(FeatureTourId.EXPORT_EPUB))

        assertEquals(FeatureTourState(), FeatureTourState.decode("{not-valid-json"))
        assertEquals(FeatureTourState(), FeatureTourState.decode(null))
        assertEquals(FeatureTourState(), FeatureTourState.decode(""))

        val withFutureKey = """{"export_audio":2,"future_tour_v9":3}"""
        val reEncoded = FeatureTourState.decode(withFutureKey)
            .markCompleted(FeatureTourId.EDIT_TERMS)
            .encode()
        assertTrue(reEncoded.contains(""""future_tour_v9":3"""))
        assertTrue(reEncoded.contains(""""export_audio":2"""))
        assertTrue(reEncoded.contains(""""edit_terms":$FEATURE_TOUR_SCHEMA_VERSION"""))
    }

    @Test
    fun markCompleted_doesNotDowngradeHigherStoredVersionAndResetWorks() {
        val upgraded = FeatureTourState()
            .markCompleted(FeatureTourId.EDIT_TERMS, version = 3)
            .markCompleted(FeatureTourId.EDIT_TERMS, version = 1)
        assertTrue(upgraded.isCompleted(FeatureTourId.EDIT_TERMS, currentVersion = 3))

        val resetOne = upgraded.reset(FeatureTourId.EDIT_TERMS)
        assertTrue(resetOne.shouldShowOnOpen(FeatureTourId.EDIT_TERMS))

        val both = FeatureTourState()
            .markCompleted(FeatureTourId.EXPORT_AUDIO)
            .markCompleted(FeatureTourId.EXPORT_EPUB)
        val resetAll = both.resetAll()
        assertTrue(resetAll.shouldShowOnOpen(FeatureTourId.EXPORT_AUDIO))
        assertTrue(resetAll.shouldShowOnOpen(FeatureTourId.EXPORT_EPUB))
    }

    @Test
    fun exportAudioTourDriver_followsRealWizardControlsReadAlongSyncCopyAndScratchpadOmission() {
        val step1Snap = ExportAudioTourSnapshot(
            wizardStep = 1,
            selectedChapterCount = 3,
            hasEpubSource = true
        )
        var phase = ExportAudioTourDriver.initialPhase(step1Snap)
        assertEquals(ExportAudioTourPhase.CHAPTER_SELECTORS, phase)

        // Advance within Step 1 to the real Next button, which requires pressing Next to advance.
        phase = ExportAudioTourDriver.nextPhase(phase, step1Snap)
        assertEquals(ExportAudioTourPhase.CHAPTER_NEXT, phase)
        val chapterNextModel = ExportAudioTourDriver.stepModel(phase, step1Snap)
        assertEquals("export_choose_output_button", chapterNextModel.targetId)
        assertTrue(chapterNextModel.requiresTargetActionToAdvance)
        assertNull(chapterNextModel.nextButtonLabel)

        // Real Step 1 -> Step 2 transition advances to audio preview FIRST.
        val step2Snap = step1Snap.copy(wizardStep = 2)
        phase = ExportAudioTourDriver.reconcile(phase, step1Snap, step2Snap)
        assertEquals(ExportAudioTourPhase.VOICE_PREVIEW, phase)
        assertEquals("create_voice_preview", ExportAudioTourDriver.stepModel(phase, step2Snap).targetId)

        // Triggering audio preview advances automatically to voice/engine selectors above preview.
        val previewDoneSnap = step2Snap.copy(previewTriggeredCount = 1)
        phase = ExportAudioTourDriver.reconcile(phase, step2Snap, previewDoneSnap)
        assertEquals(ExportAudioTourPhase.VOICE_SELECTORS, phase)
        assertEquals("create_voice_controls", ExportAudioTourDriver.stepModel(phase, previewDoneSnap).targetId)

        // Picking a voice advances automatically to Step 2 Next button.
        val voicePickedSnap = previewDoneSnap.copy(voicePickerCompletedCount = 1)
        phase = ExportAudioTourDriver.reconcile(phase, previewDoneSnap, voicePickedSnap)
        assertEquals(ExportAudioTourPhase.VOICE_NEXT, phase)
        assertEquals("create_next", ExportAudioTourDriver.stepModel(phase, voicePickedSnap).targetId)

        // Step 2 -> Step 3 highlights folder picker FIRST (without folder chosen yet).
        val step3NoFolder = voicePickedSnap.copy(wizardStep = 3, folderUri = "", folderPickCount = 0)
        phase = ExportAudioTourDriver.reconcile(phase, voicePickedSnap, step3NoFolder)
        assertEquals(ExportAudioTourPhase.OUTPUT_FOLDER, phase)
        val folderModel = ExportAudioTourDriver.stepModel(phase, step3NoFolder)
        assertEquals("export_folder_picker", folderModel.targetId)
        assertTrue(folderModel.requiresTargetActionToAdvance)
        assertFalse(folderModel.body.contains("M4B"))

        // Choosing a folder advances automatically to Read-along sync with exact required explanation.
        val step3WithFolder = step3NoFolder.copy(
            folderUri = "content://tree/audiobooks",
            folderName = "Audiobooks",
            folderPickCount = 1
        )
        phase = ExportAudioTourDriver.reconcile(phase, step3NoFolder, step3WithFolder)
        assertEquals(ExportAudioTourPhase.OUTPUT_SYNC, phase)
        val syncModel = ExportAudioTourDriver.stepModel(phase, step3WithFolder)
        assertEquals("export_read_along_sync", syncModel.targetId)
        assertEquals(
            "Keep this on to follow the book as your audio plays. Turning it off means your exported audio won't stay synced to the EPUB, and you won't have a synced transcript during audiobook playback. We recommend leaving this on.",
            syncModel.body
        )

        // Details -> Output Next -> Review Summary -> Review Export -> Walkthrough finished!
        phase = ExportAudioTourDriver.nextPhase(phase, step3WithFolder)
        assertEquals(ExportAudioTourPhase.OUTPUT_DETAILS, phase)
        phase = ExportAudioTourDriver.nextPhase(phase, step3WithFolder)
        assertEquals(ExportAudioTourPhase.OUTPUT_NEXT, phase)

        val step4Snap = step3WithFolder.copy(wizardStep = 4)
        phase = ExportAudioTourDriver.reconcile(phase, step3WithFolder, step4Snap)
        assertEquals(ExportAudioTourPhase.REVIEW_SUMMARY, phase)
        phase = ExportAudioTourDriver.nextPhase(phase, step4Snap)
        assertEquals(ExportAudioTourPhase.REVIEW_EXPORT, phase)
        assertEquals("start_batch_export_button", ExportAudioTourDriver.stepModel(phase, step4Snap).targetId)

        phase = ExportAudioTourDriver.nextPhase(phase, step4Snap)
        assertEquals(ExportAudioTourPhase.FINISHED, phase)
        val finishedModel = ExportAudioTourDriver.stepModel(phase, step4Snap)
        assertTrue(finishedModel.isFinished)
        assertEquals("Walkthrough finished!", finishedModel.title)

        // Back navigation across wizard boundary returns both phase and target wizard step.
        val (backFromVoice, targetStepFromVoice) = ExportAudioTourDriver.backPhase(
            ExportAudioTourPhase.VOICE_PREVIEW,
            step2Snap
        )
        assertEquals(ExportAudioTourPhase.CHAPTER_NEXT, backFromVoice)
        assertEquals(1, targetStepFromVoice)

        // Scratchpad omits OUTPUT_SYNC completely.
        val scratchSnap = step3WithFolder.copy(hasEpubSource = false)
        assertFalse(ExportAudioTourDriver.activePhases(false).contains(ExportAudioTourPhase.OUTPUT_SYNC))
        val afterFolderScratch = ExportAudioTourDriver.reconcile(
            ExportAudioTourPhase.OUTPUT_FOLDER,
            step3NoFolder.copy(hasEpubSource = false),
            scratchSnap
        )
        assertEquals(ExportAudioTourPhase.OUTPUT_DETAILS, afterFolderScratch)
    }

    @Test
    fun exportEpubTourDriver_tracksWizardStepsAndEpubCheckAvailability() {
        val snapWithCheck = ExportEpubTourSnapshot(wizardStep = 4, epubCheckAvailable = true)
        val snapNoCheck = ExportEpubTourSnapshot(wizardStep = 4, epubCheckAvailable = false)

        val checkStepWith = ExportEpubTourDriver.stepModel(ExportEpubTourPhase.CHECK_OPTIONS, snapWithCheck)
        val checkStepWithout = ExportEpubTourDriver.stepModel(ExportEpubTourPhase.CHECK_OPTIONS, snapNoCheck)
        assertTrue(checkStepWith.body.contains("Official EPUBCheck"))
        assertFalse(checkStepWithout.body.contains("Official EPUBCheck"))

        val (backPhase, backWizardStep) = ExportEpubTourDriver.backPhase(ExportEpubTourPhase.APPLY_RULES)
        assertEquals(ExportEpubTourPhase.STEP1_NEXT, backPhase)
        assertEquals(1, backWizardStep)

        val finished = ExportEpubTourDriver.stepModel(ExportEpubTourPhase.FINISHED, snapWithCheck)
        assertTrue(finished.isFinished)
        assertEquals("Walkthrough finished!", finished.title)
    }

    @Test
    fun editTermsAndPronunciationDrivers_adaptBetweenScreenAndDialogCleanly() {
        // Edit Terms sheet -> dialog -> back to sheet without auto-saving book text.
        val sheetNoEntries = EditTermsTourSnapshot(isDialogOpen = false, hasEntries = false)
        assertFalse(EditTermsTourDriver.activePhases(sheetNoEntries).contains(EditTermsTourPhase.SHEET_LIST))

        val dialogBookScope = EditTermsTourSnapshot(
            isDialogOpen = true,
            isParagraphMode = false,
            isBookScope = true
        )
        var editPhase = EditTermsTourDriver.reconcile(
            EditTermsTourPhase.SHEET_PRIMARY_ACTION,
            sheetNoEntries,
            dialogBookScope
        )
        assertEquals(EditTermsTourPhase.DIALOG_SCOPE, editPhase)
        assertTrue(EditTermsTourDriver.activePhases(dialogBookScope).contains(EditTermsTourPhase.DIALOG_MATCH))

        val dialogParagraph = dialogBookScope.copy(isParagraphMode = true, isBookScope = false)
        editPhase = EditTermsTourDriver.reconcile(editPhase, dialogBookScope, dialogParagraph)
        assertEquals(EditTermsTourPhase.DIALOG_ORIGINAL, editPhase)
        assertFalse(EditTermsTourDriver.activePhases(dialogParagraph).contains(EditTermsTourPhase.DIALOG_MATCH))

        // Pronunciation rules screen -> open dialog -> test pronunciation auto-advance -> close dialog.
        val rulesScreen = PronunciationRulesTourSnapshot(
            isDialogOpen = false,
            showBookFilter = true,
            hasRules = true
        )
        assertTrue(PronunciationRulesTourDriver.activePhases(rulesScreen).contains(PronunciationRulesTourPhase.SCREEN_BOOK_FILTER))

        val rulesDialog = rulesScreen.copy(isDialogOpen = true)
        var rulesPhase = PronunciationRulesTourDriver.reconcile(
            PronunciationRulesTourPhase.SCREEN_ADD_FAB,
            rulesScreen,
            rulesDialog
        )
        assertEquals(PronunciationRulesTourPhase.DIALOG_INPUTS, rulesPhase)

        rulesPhase = PronunciationRulesTourDriver.nextPhase(rulesPhase, rulesDialog)
        assertEquals(PronunciationRulesTourPhase.DIALOG_TEST, rulesPhase)

        val afterTestTap = rulesDialog.copy(testTappedCount = 1)
        rulesPhase = PronunciationRulesTourDriver.reconcile(rulesPhase, rulesDialog, afterTestTap)
        assertEquals(PronunciationRulesTourPhase.DIALOG_SCOPE, rulesPhase)

        val backToScreen = afterTestTap.copy(isDialogOpen = false)
        rulesPhase = PronunciationRulesTourDriver.reconcile(rulesPhase, afterTestTap, backToScreen)
        assertEquals(PronunciationRulesTourPhase.SCREEN_LIST_AND_BACKUP, rulesPhase)
    }
}
