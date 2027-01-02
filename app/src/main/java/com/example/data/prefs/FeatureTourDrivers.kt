package com.example.data.prefs

/**
 * Render model produced by each feature's interactive tour state machine.
 */
data class TourOverlayStep(
    val phaseId: String,
    val targetId: String?,
    val title: String,
    val body: String,
    val stepNumber: Int,
    val totalSteps: Int,
    val isFinished: Boolean = false,
    val requiresTargetActionToAdvance: Boolean = false,
    val nextButtonLabel: String? = "Next",
    val actionHint: String? = null,
    val blockedReason: String? = null,
    val canGoBack: Boolean = false
)

// =============================================================================
// 1. Export Audio interactive walkthrough
// =============================================================================

enum class ExportAudioTourPhase {
    CHAPTER_SELECTORS,
    CHAPTER_NEXT,
    VOICE_PREVIEW,
    VOICE_SELECTORS,
    VOICE_NEXT,
    OUTPUT_FOLDER,
    OUTPUT_SYNC,
    OUTPUT_DETAILS,
    OUTPUT_NEXT,
    REVIEW_SUMMARY,
    REVIEW_EXPORT,
    FINISHED
}

data class ExportAudioTourSnapshot(
    val wizardStep: Int = 1,
    val selectedChapterCount: Int = 0,
    val hasEpubSource: Boolean = true,
    val previewTriggeredCount: Int = 0,
    val voicePickerCompletedCount: Int = 0,
    val folderUri: String = "",
    val folderName: String = "",
    val folderPickCount: Int = 0,
    val syncWithEpub: Boolean = true,
    val exportStartedCount: Int = 0
)

object ExportAudioTourDriver {

    const val READ_ALONG_SYNC_EXPLANATION =
        "Keep this on to follow the book as your audio plays. Turning it off means your exported audio won't stay synced to the EPUB, and you won't have a synced transcript during audiobook playback. We recommend leaving this on."

    fun activePhases(hasEpubSource: Boolean): List<ExportAudioTourPhase> = buildList {
        add(ExportAudioTourPhase.CHAPTER_SELECTORS)
        add(ExportAudioTourPhase.CHAPTER_NEXT)
        add(ExportAudioTourPhase.VOICE_PREVIEW)
        add(ExportAudioTourPhase.VOICE_SELECTORS)
        add(ExportAudioTourPhase.VOICE_NEXT)
        add(ExportAudioTourPhase.OUTPUT_FOLDER)
        if (hasEpubSource) add(ExportAudioTourPhase.OUTPUT_SYNC)
        add(ExportAudioTourPhase.OUTPUT_DETAILS)
        add(ExportAudioTourPhase.OUTPUT_NEXT)
        add(ExportAudioTourPhase.REVIEW_SUMMARY)
        add(ExportAudioTourPhase.REVIEW_EXPORT)
    }

    fun initialPhase(snapshot: ExportAudioTourSnapshot): ExportAudioTourPhase =
        when (snapshot.wizardStep) {
            2 -> ExportAudioTourPhase.VOICE_PREVIEW
            3 -> ExportAudioTourPhase.OUTPUT_FOLDER
            4 -> ExportAudioTourPhase.REVIEW_SUMMARY
            else -> ExportAudioTourPhase.CHAPTER_SELECTORS
        }

    fun reconcile(
        current: ExportAudioTourPhase,
        prev: ExportAudioTourSnapshot,
        next: ExportAudioTourSnapshot
    ): ExportAudioTourPhase {
        if (current == ExportAudioTourPhase.FINISHED) return current
        if (next.exportStartedCount > prev.exportStartedCount) {
            return ExportAudioTourPhase.FINISHED
        }

        // Wizard step navigation always keeps the spotlight synchronized with the visible step.
        if (next.wizardStep != prev.wizardStep) {
            return when {
                next.wizardStep == 1 -> if (prev.wizardStep > 1) {
                    ExportAudioTourPhase.CHAPTER_NEXT
                } else {
                    ExportAudioTourPhase.CHAPTER_SELECTORS
                }
                next.wizardStep == 2 -> if (prev.wizardStep < 2) {
                    ExportAudioTourPhase.VOICE_PREVIEW
                } else {
                    ExportAudioTourPhase.VOICE_NEXT
                }
                next.wizardStep == 3 -> if (prev.wizardStep < 3) {
                    ExportAudioTourPhase.OUTPUT_FOLDER
                } else {
                    ExportAudioTourPhase.OUTPUT_NEXT
                }
                next.wizardStep == 4 -> ExportAudioTourPhase.REVIEW_SUMMARY
                else -> current
            }
        }

        // Within-step action-driven advancement.
        return when (current) {
            ExportAudioTourPhase.VOICE_PREVIEW ->
                if (next.previewTriggeredCount > prev.previewTriggeredCount) {
                    ExportAudioTourPhase.VOICE_SELECTORS
                } else {
                    current
                }
            ExportAudioTourPhase.VOICE_SELECTORS ->
                if (next.voicePickerCompletedCount > prev.voicePickerCompletedCount) {
                    ExportAudioTourPhase.VOICE_NEXT
                } else {
                    current
                }
            ExportAudioTourPhase.OUTPUT_FOLDER -> {
                val folderChangedOrNewlySet =
                    next.folderPickCount > prev.folderPickCount ||
                        (prev.folderUri.isBlank() && next.folderUri.isNotBlank())
                if (folderChangedOrNewlySet) {
                    if (next.hasEpubSource) ExportAudioTourPhase.OUTPUT_SYNC else ExportAudioTourPhase.OUTPUT_DETAILS
                } else {
                    current
                }
            }
            ExportAudioTourPhase.OUTPUT_SYNC ->
                if (!next.hasEpubSource) ExportAudioTourPhase.OUTPUT_DETAILS else current
            else -> current
        }
    }

    fun nextPhase(
        current: ExportAudioTourPhase,
        snapshot: ExportAudioTourSnapshot
    ): ExportAudioTourPhase = when (current) {
        ExportAudioTourPhase.CHAPTER_SELECTORS -> ExportAudioTourPhase.CHAPTER_NEXT
        ExportAudioTourPhase.CHAPTER_NEXT -> ExportAudioTourPhase.VOICE_PREVIEW
        ExportAudioTourPhase.VOICE_PREVIEW -> ExportAudioTourPhase.VOICE_SELECTORS
        ExportAudioTourPhase.VOICE_SELECTORS -> ExportAudioTourPhase.VOICE_NEXT
        ExportAudioTourPhase.VOICE_NEXT -> ExportAudioTourPhase.OUTPUT_FOLDER
        ExportAudioTourPhase.OUTPUT_FOLDER ->
            if (snapshot.hasEpubSource) ExportAudioTourPhase.OUTPUT_SYNC else ExportAudioTourPhase.OUTPUT_DETAILS
        ExportAudioTourPhase.OUTPUT_SYNC -> ExportAudioTourPhase.OUTPUT_DETAILS
        ExportAudioTourPhase.OUTPUT_DETAILS -> ExportAudioTourPhase.OUTPUT_NEXT
        ExportAudioTourPhase.OUTPUT_NEXT -> ExportAudioTourPhase.REVIEW_SUMMARY
        ExportAudioTourPhase.REVIEW_SUMMARY -> ExportAudioTourPhase.REVIEW_EXPORT
        ExportAudioTourPhase.REVIEW_EXPORT -> ExportAudioTourPhase.FINISHED
        ExportAudioTourPhase.FINISHED -> ExportAudioTourPhase.FINISHED
    }

    /**
     * Returns `(previousPhase, requiredWizardStepOrNull)` so backing out from the first target
     * of a wizard step smoothly navigates the underlying wizard back as well.
     */
    fun backPhase(
        current: ExportAudioTourPhase,
        snapshot: ExportAudioTourSnapshot
    ): Pair<ExportAudioTourPhase, Int?> = when (current) {
        ExportAudioTourPhase.CHAPTER_SELECTORS -> ExportAudioTourPhase.CHAPTER_SELECTORS to null
        ExportAudioTourPhase.CHAPTER_NEXT -> ExportAudioTourPhase.CHAPTER_SELECTORS to null
        ExportAudioTourPhase.VOICE_PREVIEW -> ExportAudioTourPhase.CHAPTER_NEXT to 1
        ExportAudioTourPhase.VOICE_SELECTORS -> ExportAudioTourPhase.VOICE_PREVIEW to null
        ExportAudioTourPhase.VOICE_NEXT -> ExportAudioTourPhase.VOICE_SELECTORS to null
        ExportAudioTourPhase.OUTPUT_FOLDER -> ExportAudioTourPhase.VOICE_NEXT to 2
        ExportAudioTourPhase.OUTPUT_SYNC -> ExportAudioTourPhase.OUTPUT_FOLDER to null
        ExportAudioTourPhase.OUTPUT_DETAILS ->
            (if (snapshot.hasEpubSource) ExportAudioTourPhase.OUTPUT_SYNC else ExportAudioTourPhase.OUTPUT_FOLDER) to null
        ExportAudioTourPhase.OUTPUT_NEXT -> ExportAudioTourPhase.OUTPUT_DETAILS to null
        ExportAudioTourPhase.REVIEW_SUMMARY -> ExportAudioTourPhase.OUTPUT_NEXT to 3
        ExportAudioTourPhase.REVIEW_EXPORT -> ExportAudioTourPhase.REVIEW_SUMMARY to null
        ExportAudioTourPhase.FINISHED -> ExportAudioTourPhase.REVIEW_EXPORT to null
    }

    fun stepModel(
        phase: ExportAudioTourPhase,
        snapshot: ExportAudioTourSnapshot
    ): TourOverlayStep {
        val phases = activePhases(snapshot.hasEpubSource)
        val total = phases.size
        val stepNum = (phases.indexOf(phase).takeIf { it >= 0 } ?: (total - 1)) + 1
        val canProceedChapters = snapshot.selectedChapterCount > 0
        val hasFolder = snapshot.folderUri.isNotBlank()

        return when (phase) {
            ExportAudioTourPhase.CHAPTER_SELECTORS -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "export_chapter_selectors",
                title = "Select your chapters",
                body = "Use Select all, Deselect all, Select a range, or Deselect first 4, or tap and drag chapters in the list below.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                actionHint = "${snapshot.selectedChapterCount} selected right now",
                canGoBack = false
            )
            ExportAudioTourPhase.CHAPTER_NEXT -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "export_choose_output_button",
                title = "Go to voice settings",
                body = "Tap Next: Choose a voice below to pick your narrator voice and preview how it sounds.",
                stepNumber = stepNum,
                totalSteps = total,
                requiresTargetActionToAdvance = true,
                nextButtonLabel = null,
                actionHint = if (canProceedChapters) "Tap Next: Choose a voice to continue" else null,
                blockedReason = if (!canProceedChapters) "Select at least one chapter first." else null,
                canGoBack = true
            )
            ExportAudioTourPhase.VOICE_PREVIEW -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "create_voice_preview",
                title = "Preview your first chapter",
                body = "Tap Preview first selected chapter to test how the selected narrator voice reads your opening lines.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                actionHint = "Try the preview button, or tap Next",
                canGoBack = true
            )
            ExportAudioTourPhase.VOICE_SELECTORS -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "create_voice_controls",
                title = "Engine, voice & delivery",
                body = "Tap Change engine, language or voice above the preview to switch your TTS engine or voice, and tune Speed and Pitch.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                actionHint = "Change voice settings if needed, then continue",
                canGoBack = true
            )
            ExportAudioTourPhase.VOICE_NEXT -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "create_next",
                title = "Continue to output & details",
                body = "Tap Next: Output & details below to pick your MP3 destination folder and sync settings.",
                stepNumber = stepNum,
                totalSteps = total,
                requiresTargetActionToAdvance = true,
                nextButtonLabel = null,
                actionHint = "Tap Next: Output & details to continue",
                canGoBack = true
            )
            ExportAudioTourPhase.OUTPUT_FOLDER -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "export_folder_picker",
                title = "Choose where MP3 chapters save",
                body = "Pick a saved folder or tap Choose Output Folder to save one MP3 per selected chapter without modifying your book.",
                stepNumber = stepNum,
                totalSteps = total,
                requiresTargetActionToAdvance = !hasFolder,
                nextButtonLabel = if (hasFolder) "Use this folder" else null,
                actionHint = if (hasFolder) {
                    "Selected: ${snapshot.folderName.ifBlank { "Folder ready" }} — pick another or continue"
                } else {
                    "Choose a folder above to continue"
                },
                canGoBack = true
            )
            ExportAudioTourPhase.OUTPUT_SYNC -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "export_read_along_sync",
                title = "Read-along sync",
                body = READ_ALONG_SYNC_EXPLANATION,
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                actionHint = if (snapshot.syncWithEpub) "Currently On (recommended)" else "Currently Off",
                canGoBack = true
            )
            ExportAudioTourPhase.OUTPUT_DETAILS -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "export_audiobook_details",
                title = "Cover art & MP3 tags",
                body = "Choose whether to include cover art and edit optional MP3 metadata tags such as Title, Author, Narrator, or Year.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = true
            )
            ExportAudioTourPhase.OUTPUT_NEXT -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "export_next_review_button",
                title = "Review your export",
                body = "Tap Next: Review to check your full summary before creating any audio files.",
                stepNumber = stepNum,
                totalSteps = total,
                requiresTargetActionToAdvance = true,
                nextButtonLabel = null,
                actionHint = if (hasFolder) "Tap Next: Review to continue" else null,
                blockedReason = if (!hasFolder) "Choose an output folder first." else null,
                canGoBack = true
            )
            ExportAudioTourPhase.REVIEW_SUMMARY -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "export_review_summary",
                title = "Confirm chapters, voice & folder",
                body = "Review your selected chapters, narrator, destination folder, and Read-along sync status before starting.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = true
            )
            ExportAudioTourPhase.REVIEW_EXPORT -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "start_batch_export_button",
                title = "Start export when ready",
                body = "Tap Start export to begin writing MP3 files. You can pause, resume, or cancel anytime. Completing this guide never starts export automatically.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Finish",
                actionHint = "Tap Finish to complete this guide, or Start export directly",
                canGoBack = true
            )
            ExportAudioTourPhase.FINISHED -> TourOverlayStep(
                phaseId = phase.name,
                targetId = null,
                title = "Walkthrough finished!",
                body = "Continue with your current settings so you can start exporting whenever you're ready, or start over to reset uncommitted wizard inputs back to Step 1.",
                stepNumber = total,
                totalSteps = total,
                isFinished = true,
                nextButtonLabel = null,
                canGoBack = false
            )
        }
    }
}

// =============================================================================
// 2. Export EPUB interactive walkthrough
// =============================================================================

enum class ExportEpubTourPhase {
    SOURCE_BOOK,
    STEP1_NEXT,
    APPLY_RULES,
    REVIEW_RULES,
    STEP2_NEXT,
    DETAILS_META,
    DETAILS_COVER,
    STEP3_NEXT,
    CHECK_OPTIONS,
    STEP4_NEXT,
    REVIEW_SUMMARY,
    EXPORT_BUTTON,
    FINISHED
}

data class ExportEpubTourSnapshot(
    val wizardStep: Int = 1,
    val eligibleRuleCount: Int = 0,
    val epubCheckAvailable: Boolean = false,
    val checkMode: String = "builtin"
)

object ExportEpubTourDriver {

    val activePhases: List<ExportEpubTourPhase> = listOf(
        ExportEpubTourPhase.SOURCE_BOOK,
        ExportEpubTourPhase.STEP1_NEXT,
        ExportEpubTourPhase.APPLY_RULES,
        ExportEpubTourPhase.REVIEW_RULES,
        ExportEpubTourPhase.STEP2_NEXT,
        ExportEpubTourPhase.DETAILS_META,
        ExportEpubTourPhase.DETAILS_COVER,
        ExportEpubTourPhase.STEP3_NEXT,
        ExportEpubTourPhase.CHECK_OPTIONS,
        ExportEpubTourPhase.STEP4_NEXT,
        ExportEpubTourPhase.REVIEW_SUMMARY,
        ExportEpubTourPhase.EXPORT_BUTTON
    )

    fun initialPhase(snapshot: ExportEpubTourSnapshot): ExportEpubTourPhase =
        when (snapshot.wizardStep) {
            2 -> ExportEpubTourPhase.APPLY_RULES
            3 -> ExportEpubTourPhase.DETAILS_META
            4 -> ExportEpubTourPhase.CHECK_OPTIONS
            5 -> ExportEpubTourPhase.REVIEW_SUMMARY
            else -> ExportEpubTourPhase.SOURCE_BOOK
        }

    fun reconcile(
        current: ExportEpubTourPhase,
        prev: ExportEpubTourSnapshot,
        next: ExportEpubTourSnapshot
    ): ExportEpubTourPhase {
        if (current == ExportEpubTourPhase.FINISHED) return current
        if (next.wizardStep == prev.wizardStep) return current
        return when (next.wizardStep) {
            1 -> if (prev.wizardStep > 1) ExportEpubTourPhase.STEP1_NEXT else ExportEpubTourPhase.SOURCE_BOOK
            2 -> if (prev.wizardStep < 2) ExportEpubTourPhase.APPLY_RULES else ExportEpubTourPhase.STEP2_NEXT
            3 -> if (prev.wizardStep < 3) ExportEpubTourPhase.DETAILS_META else ExportEpubTourPhase.STEP3_NEXT
            4 -> if (prev.wizardStep < 4) ExportEpubTourPhase.CHECK_OPTIONS else ExportEpubTourPhase.STEP4_NEXT
            else -> ExportEpubTourPhase.REVIEW_SUMMARY
        }
    }

    fun nextPhase(current: ExportEpubTourPhase): ExportEpubTourPhase = when (current) {
        ExportEpubTourPhase.SOURCE_BOOK -> ExportEpubTourPhase.STEP1_NEXT
        ExportEpubTourPhase.STEP1_NEXT -> ExportEpubTourPhase.APPLY_RULES
        ExportEpubTourPhase.APPLY_RULES -> ExportEpubTourPhase.REVIEW_RULES
        ExportEpubTourPhase.REVIEW_RULES -> ExportEpubTourPhase.STEP2_NEXT
        ExportEpubTourPhase.STEP2_NEXT -> ExportEpubTourPhase.DETAILS_META
        ExportEpubTourPhase.DETAILS_META -> ExportEpubTourPhase.DETAILS_COVER
        ExportEpubTourPhase.DETAILS_COVER -> ExportEpubTourPhase.STEP3_NEXT
        ExportEpubTourPhase.STEP3_NEXT -> ExportEpubTourPhase.CHECK_OPTIONS
        ExportEpubTourPhase.CHECK_OPTIONS -> ExportEpubTourPhase.STEP4_NEXT
        ExportEpubTourPhase.STEP4_NEXT -> ExportEpubTourPhase.REVIEW_SUMMARY
        ExportEpubTourPhase.REVIEW_SUMMARY -> ExportEpubTourPhase.EXPORT_BUTTON
        ExportEpubTourPhase.EXPORT_BUTTON -> ExportEpubTourPhase.FINISHED
        ExportEpubTourPhase.FINISHED -> ExportEpubTourPhase.FINISHED
    }

    fun backPhase(current: ExportEpubTourPhase): Pair<ExportEpubTourPhase, Int?> = when (current) {
        ExportEpubTourPhase.SOURCE_BOOK -> ExportEpubTourPhase.SOURCE_BOOK to null
        ExportEpubTourPhase.STEP1_NEXT -> ExportEpubTourPhase.SOURCE_BOOK to null
        ExportEpubTourPhase.APPLY_RULES -> ExportEpubTourPhase.STEP1_NEXT to 1
        ExportEpubTourPhase.REVIEW_RULES -> ExportEpubTourPhase.APPLY_RULES to null
        ExportEpubTourPhase.STEP2_NEXT -> ExportEpubTourPhase.REVIEW_RULES to null
        ExportEpubTourPhase.DETAILS_META -> ExportEpubTourPhase.STEP2_NEXT to 2
        ExportEpubTourPhase.DETAILS_COVER -> ExportEpubTourPhase.DETAILS_META to null
        ExportEpubTourPhase.STEP3_NEXT -> ExportEpubTourPhase.DETAILS_COVER to null
        ExportEpubTourPhase.CHECK_OPTIONS -> ExportEpubTourPhase.STEP3_NEXT to 3
        ExportEpubTourPhase.STEP4_NEXT -> ExportEpubTourPhase.CHECK_OPTIONS to null
        ExportEpubTourPhase.REVIEW_SUMMARY -> ExportEpubTourPhase.STEP4_NEXT to 4
        ExportEpubTourPhase.EXPORT_BUTTON -> ExportEpubTourPhase.REVIEW_SUMMARY to null
        ExportEpubTourPhase.FINISHED -> ExportEpubTourPhase.EXPORT_BUTTON to null
    }

    fun stepModel(
        phase: ExportEpubTourPhase,
        snapshot: ExportEpubTourSnapshot
    ): TourOverlayStep {
        val total = activePhases.size
        val stepNum = (activePhases.indexOf(phase).takeIf { it >= 0 } ?: (total - 1)) + 1
        return when (phase) {
            ExportEpubTourPhase.SOURCE_BOOK -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_source_book_card",
                title = "Source EPUB stays untouched",
                body = "Exporting builds a brand-new edited EPUB file. LexiVoice never overwrites your original book.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = false
            )
            ExportEpubTourPhase.STEP1_NEXT -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_next_step",
                title = "Move to text changes",
                body = "Tap Next: Text changes below to decide whether your book's display edits are baked into the copy.",
                stepNumber = stepNum,
                totalSteps = total,
                requiresTargetActionToAdvance = true,
                nextButtonLabel = null,
                actionHint = "Tap Next: Text changes to continue",
                canGoBack = true
            )
            ExportEpubTourPhase.APPLY_RULES -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_apply_rules",
                title = "Include display text edits",
                body = if (snapshot.eligibleRuleCount == 0) {
                    "There are no eligible display edits for this book yet, so this switch stays off. Pronunciation-only and disabled rules stay out."
                } else {
                    "Include your ${snapshot.eligibleRuleCount} enabled display replacement(s) in the exported EPUB. Speech-only rules are never applied to book text."
                },
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = true
            )
            ExportEpubTourPhase.REVIEW_RULES -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_review_rules",
                title = "Review rules if needed",
                body = "Tap Review rules anytime to check or toggle this book's rules before exporting.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = true
            )
            ExportEpubTourPhase.STEP2_NEXT -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_step2_next",
                title = "Continue to details & cover",
                body = "Tap Next: Details & cover below to edit optional metadata fields or cover art.",
                stepNumber = stepNum,
                totalSteps = total,
                requiresTargetActionToAdvance = true,
                nextButtonLabel = null,
                actionHint = "Tap Next: Details & cover to continue",
                canGoBack = true
            )
            ExportEpubTourPhase.DETAILS_META -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_details_section",
                title = "Optional metadata updates",
                body = "Update Title, Author, Series, or open More details. Any field left unchanged keeps the original book value.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = true
            )
            ExportEpubTourPhase.DETAILS_COVER -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_cover_pick",
                title = "Replace or keep cover image",
                body = "Tap Choose image to embed a custom cover in the exported EPUB, or keep the original cover.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = true
            )
            ExportEpubTourPhase.STEP3_NEXT -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_step3_next",
                title = "Continue to check options",
                body = "Tap Next: Choose a check below to pick how LexiVoice checks your exported EPUB.",
                stepNumber = stepNum,
                totalSteps = total,
                requiresTargetActionToAdvance = true,
                nextButtonLabel = null,
                actionHint = "Tap Next: Choose a check to continue",
                canGoBack = true
            )
            ExportEpubTourPhase.CHECK_OPTIONS -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_check_options",
                title = "Validate the exported copy",
                body = if (snapshot.epubCheckAvailable) {
                    "Pick Built-in check, Official EPUBCheck (downloaded once on demand), or Skip. Validation checks only the exported copy."
                } else {
                    "Pick Built-in check for an on-device structural check, or Skip. Checks run only on the exported copy."
                },
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = true
            )
            ExportEpubTourPhase.STEP4_NEXT -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_step4_next",
                title = "Continue to final review",
                body = "Tap Next: Export below to inspect your change summary and destination.",
                stepNumber = stepNum,
                totalSteps = total,
                requiresTargetActionToAdvance = true,
                nextButtonLabel = null,
                actionHint = "Tap Next: Export to continue",
                canGoBack = true
            )
            ExportEpubTourPhase.REVIEW_SUMMARY -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_review_summary",
                title = "Check your export summary",
                body = "Confirm which text changes, metadata updates, cover, and validation check are active before choosing an output file.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = true
            )
            ExportEpubTourPhase.EXPORT_BUTTON -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "epub_export_button",
                title = "Save to a separate EPUB file",
                body = "Tap Export edited book when ready to choose a separate destination file. Only one edited EPUB export runs at a time.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Finish",
                actionHint = "Tap Finish to complete this guide, or Export directly",
                canGoBack = true
            )
            ExportEpubTourPhase.FINISHED -> TourOverlayStep(
                phaseId = phase.name,
                targetId = null,
                title = "Walkthrough finished!",
                body = "Continue with your current settings so you can export whenever you're ready, or start over to reset uncommitted wizard inputs back to Step 1.",
                stepNumber = total,
                totalSteps = total,
                isFinished = true,
                nextButtonLabel = null,
                canGoBack = false
            )
        }
    }
}

// =============================================================================
// 3. Edit Terms interactive walkthrough (Sheet + Editor Dialog)
// =============================================================================

enum class EditTermsTourPhase {
    SHEET_TABS,
    SHEET_PRIMARY_ACTION,
    SHEET_LIST,
    SHEET_EXPORT,
    DIALOG_SCOPE,
    DIALOG_ORIGINAL,
    DIALOG_REPLACEMENT,
    DIALOG_MATCH,
    DIALOG_SAVE,
    FINISHED
}

data class EditTermsTourSnapshot(
    val isDialogOpen: Boolean = false,
    val isParagraphMode: Boolean = false,
    val isBookScope: Boolean = false,
    val hasSelectedAction: Boolean = false,
    val hasEntries: Boolean = false,
    val selectedTab: Int = 0,
    val launchedFromSheet: Boolean = true,
    val dialogSavedCount: Int = 0
)

object EditTermsTourDriver {

    fun activePhases(snapshot: EditTermsTourSnapshot): List<EditTermsTourPhase> = buildList {
        if (!snapshot.isDialogOpen) {
            add(EditTermsTourPhase.SHEET_TABS)
            add(EditTermsTourPhase.SHEET_PRIMARY_ACTION)
            if (snapshot.hasEntries) add(EditTermsTourPhase.SHEET_LIST)
            add(EditTermsTourPhase.SHEET_EXPORT)
        } else {
            if (!snapshot.isParagraphMode) add(EditTermsTourPhase.DIALOG_SCOPE)
            add(EditTermsTourPhase.DIALOG_ORIGINAL)
            add(EditTermsTourPhase.DIALOG_REPLACEMENT)
            if (!snapshot.isParagraphMode && snapshot.isBookScope) {
                add(EditTermsTourPhase.DIALOG_MATCH)
            }
            add(EditTermsTourPhase.DIALOG_SAVE)
        }
    }

    fun initialPhase(snapshot: EditTermsTourSnapshot): EditTermsTourPhase =
        activePhases(snapshot).first()

    fun reconcile(
        current: EditTermsTourPhase,
        prev: EditTermsTourSnapshot,
        next: EditTermsTourSnapshot
    ): EditTermsTourPhase {
        if (current == EditTermsTourPhase.FINISHED) return current
        if (next.dialogSavedCount > prev.dialogSavedCount && !next.isDialogOpen) {
            return if (next.launchedFromSheet) {
                if (next.hasEntries) EditTermsTourPhase.SHEET_LIST else EditTermsTourPhase.SHEET_EXPORT
            } else {
                EditTermsTourPhase.FINISHED
            }
        }
        if (!prev.isDialogOpen && next.isDialogOpen) {
            return if (!next.isParagraphMode) EditTermsTourPhase.DIALOG_SCOPE else EditTermsTourPhase.DIALOG_ORIGINAL
        }
        if (prev.isDialogOpen && !next.isDialogOpen) {
            return if (next.launchedFromSheet) {
                if (next.hasEntries) EditTermsTourPhase.SHEET_LIST else EditTermsTourPhase.SHEET_EXPORT
            } else {
                EditTermsTourPhase.FINISHED
            }
        }
        // Keep current phase valid if conditional scope toggles inside the dialog.
        val valid = activePhases(next)
        if (current !in valid) {
            return valid.firstOrNull() ?: EditTermsTourPhase.FINISHED
        }
        return current
    }

    fun nextPhase(
        current: EditTermsTourPhase,
        snapshot: EditTermsTourSnapshot
    ): EditTermsTourPhase {
        val phases = activePhases(snapshot)
        val idx = phases.indexOf(current)
        return if (idx >= 0 && idx < phases.lastIndex) {
            phases[idx + 1]
        } else {
            EditTermsTourPhase.FINISHED
        }
    }

    fun backPhase(
        current: EditTermsTourPhase,
        snapshot: EditTermsTourSnapshot
    ): EditTermsTourPhase {
        val phases = activePhases(snapshot)
        val idx = phases.indexOf(current)
        return if (idx > 0) phases[idx - 1] else current
    }

    fun stepModel(
        phase: EditTermsTourPhase,
        snapshot: EditTermsTourSnapshot
    ): TourOverlayStep {
        val phases = activePhases(snapshot)
        val total = phases.size.coerceAtLeast(1)
        val stepNum = (phases.indexOf(phase).takeIf { it >= 0 } ?: (total - 1)) + 1
        return when (phase) {
            EditTermsTourPhase.SHEET_TABS -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "edited_terms_tabs",
                title = "Selected text vs. This book",
                body = "Edits apply only to this book's display text and exported EPUB copies—never original files or TTS. Switch tabs for location-only vs. book-wide edits.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = false
            )
            EditTermsTourPhase.SHEET_PRIMARY_ACTION -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "edited_terms_primary_action",
                title = when {
                    snapshot.hasSelectedAction -> "Open selection editor"
                    snapshot.selectedTab == 1 -> "Add book-wide replacement"
                    else -> "Adding visual edits"
                },
                body = when {
                    snapshot.hasSelectedAction ->
                        "Tap Edit selected text to open the editor for your selection without changing book text yet."
                    snapshot.selectedTab == 1 ->
                        "Tap Add book-wide replacement to set a find-and-replace rule for this book."
                    else ->
                        "Select text while reading to add a spot edit here, or tap This book above to add a book-wide replacement."
                },
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = stepNum > 1
            )
            EditTermsTourPhase.SHEET_LIST -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "edited_terms_list_area",
                title = "Toggle, edit, or delete entries",
                body = "Use each card's switch to turn an edit on or off without deleting it, or tap Edit to adjust wording.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = stepNum > 1
            )
            EditTermsTourPhase.SHEET_EXPORT -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "reader_edit_export_copy",
                title = "Export edited EPUB copy",
                body = "Whenever you want a separate EPUB file with your enabled edits applied, tap Export edited EPUB copy below.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Finish",
                canGoBack = stepNum > 1
            )
            EditTermsTourPhase.DIALOG_SCOPE -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "edited_term_scope_section",
                title = "Location vs. This book",
                body = "Choose Selected text to edit only this spot, or This book to replace every matching occurrence across this book.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = stepNum > 1
            )
            EditTermsTourPhase.DIALOG_ORIGINAL -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "edited_term_original",
                title = "Original text",
                body = "Shows the exact passage or term being replaced. In This book scope, you can edit the target word or phrase.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = stepNum > 1
            )
            EditTermsTourPhase.DIALOG_REPLACEMENT -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "edited_term_replacement",
                title = "Replacement text",
                body = "Enter or paste the revised wording you want shown in the reader. Nothing changes in your book until you tap Save.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = stepNum > 1
            )
            EditTermsTourPhase.DIALOG_MATCH -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "edited_term_match_options",
                title = "Match case & whole word",
                body = "Control whether book-wide replacements require matching capitalization or whole words only.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = stepNum > 1
            )
            EditTermsTourPhase.DIALOG_SAVE -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "edited_term_save",
                title = "Save or cancel safely",
                body = "Tap Save to apply this visual edit to the book, or Cancel to close without changing any book text.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Finish",
                canGoBack = stepNum > 1
            )
            EditTermsTourPhase.FINISHED -> TourOverlayStep(
                phaseId = phase.name,
                targetId = null,
                title = "Walkthrough finished!",
                body = "Continue with your current settings, or start over to reset uncommitted filter and editor inputs without touching saved edits.",
                stepNumber = total,
                totalSteps = total,
                isFinished = true,
                nextButtonLabel = null,
                canGoBack = false
            )
        }
    }
}

// =============================================================================
// 4. Pronunciation Rules interactive walkthrough (Screen + Rule Editor Dialog)
// =============================================================================

enum class PronunciationRulesTourPhase {
    SCREEN_TABS,
    SCREEN_BOOK_FILTER,
    SCREEN_ADD_FAB,
    DIALOG_INPUTS,
    DIALOG_TEST,
    DIALOG_SCOPE,
    DIALOG_MATCH,
    DIALOG_SAVE,
    SCREEN_LIST_AND_BACKUP,
    FINISHED
}

data class PronunciationRulesTourSnapshot(
    val isDialogOpen: Boolean = false,
    val legacyDisplayMode: Boolean = false,
    val showBookFilter: Boolean = false,
    val hasRules: Boolean = false,
    val testTappedCount: Int = 0,
    val savedCount: Int = 0
)

object PronunciationRulesTourDriver {

    fun activePhases(snapshot: PronunciationRulesTourSnapshot): List<PronunciationRulesTourPhase> =
        if (snapshot.isDialogOpen) {
            listOf(
                PronunciationRulesTourPhase.DIALOG_INPUTS,
                PronunciationRulesTourPhase.DIALOG_TEST,
                PronunciationRulesTourPhase.DIALOG_SCOPE,
                PronunciationRulesTourPhase.DIALOG_MATCH,
                PronunciationRulesTourPhase.DIALOG_SAVE
            )
        } else {
            buildList {
                add(PronunciationRulesTourPhase.SCREEN_TABS)
                if (snapshot.showBookFilter) add(PronunciationRulesTourPhase.SCREEN_BOOK_FILTER)
                if (!snapshot.legacyDisplayMode) add(PronunciationRulesTourPhase.SCREEN_ADD_FAB)
                add(PronunciationRulesTourPhase.SCREEN_LIST_AND_BACKUP)
            }
        }

    fun initialPhase(snapshot: PronunciationRulesTourSnapshot): PronunciationRulesTourPhase =
        activePhases(snapshot).first()

    fun reconcile(
        current: PronunciationRulesTourPhase,
        prev: PronunciationRulesTourSnapshot,
        next: PronunciationRulesTourSnapshot
    ): PronunciationRulesTourPhase {
        if (current == PronunciationRulesTourPhase.FINISHED) return current
        if (!prev.isDialogOpen && next.isDialogOpen) {
            return PronunciationRulesTourPhase.DIALOG_INPUTS
        }
        if (prev.isDialogOpen && !next.isDialogOpen) {
            return PronunciationRulesTourPhase.SCREEN_LIST_AND_BACKUP
        }
        if (current == PronunciationRulesTourPhase.DIALOG_TEST && next.testTappedCount > prev.testTappedCount) {
            return PronunciationRulesTourPhase.DIALOG_SCOPE
        }
        val valid = activePhases(next)
        if (current !in valid) {
            return valid.firstOrNull() ?: PronunciationRulesTourPhase.FINISHED
        }
        return current
    }

    fun nextPhase(
        current: PronunciationRulesTourPhase,
        snapshot: PronunciationRulesTourSnapshot
    ): PronunciationRulesTourPhase {
        val phases = activePhases(snapshot)
        val idx = phases.indexOf(current)
        return if (idx >= 0 && idx < phases.lastIndex) {
            phases[idx + 1]
        } else {
            PronunciationRulesTourPhase.FINISHED
        }
    }

    fun backPhase(
        current: PronunciationRulesTourPhase,
        snapshot: PronunciationRulesTourSnapshot
    ): PronunciationRulesTourPhase {
        val phases = activePhases(snapshot)
        val idx = phases.indexOf(current)
        return if (idx > 0) phases[idx - 1] else current
    }

    fun stepModel(
        phase: PronunciationRulesTourPhase,
        snapshot: PronunciationRulesTourSnapshot
    ): TourOverlayStep {
        val phases = activePhases(snapshot)
        val total = phases.size.coerceAtLeast(1)
        val stepNum = (phases.indexOf(phase).takeIf { it >= 0 } ?: (total - 1)) + 1
        return when (phase) {
            PronunciationRulesTourPhase.SCREEN_TABS -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "pronunciation_tabs",
                title = "Book rules override Global rules",
                body = "Pronunciation rules change how TTS reads words aloud and exports MP3s without editing book text. Book rules run before Global rules.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = false
            )
            PronunciationRulesTourPhase.SCREEN_BOOK_FILTER -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "pronunciation_book_filter",
                title = "Filter by book",
                body = "Narrow the list to one book's rules, or keep All books selected to inspect everything.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = stepNum > 1
            )
            PronunciationRulesTourPhase.SCREEN_ADD_FAB -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "add_pronunciation_rule_fab",
                title = "Add or try a rule",
                body = "Tap Add rule to open the editor and walk through inputs and voice testing, or tap Next to view backups and switches.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                actionHint = "Tap Add rule to open the editor, or Next",
                canGoBack = stepNum > 1
            )
            PronunciationRulesTourPhase.DIALOG_INPUTS -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "pronunciation_dialog_inputs",
                title = "Written word & spoken form",
                body = "Enter the word as printed in Original word or phrase, then type how TTS should speak it in Speak as.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = false
            )
            PronunciationRulesTourPhase.DIALOG_TEST -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "pronunciation_test_button",
                title = "Preview the pronunciation",
                body = "Tap Test Pronunciation to hear the spoken replacement immediately before creating any rule.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                actionHint = "Try Test Pronunciation or tap Next",
                canGoBack = true
            )
            PronunciationRulesTourPhase.DIALOG_SCOPE -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "pronunciation_scope_section",
                title = "All books vs. This book",
                body = "Apply the rule globally across all books, or scope it to one specific book.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = true
            )
            PronunciationRulesTourPhase.DIALOG_MATCH -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "pronunciation_match_options",
                title = "Match case & whole word",
                body = "Require exact capitalization or whole-word boundaries so short names don't match inside larger words.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = true
            )
            PronunciationRulesTourPhase.DIALOG_SAVE -> TourOverlayStep(
                phaseId = phase.name,
                targetId = "save_pronunciation_rule_button",
                title = "Save or cancel",
                body = "Tap Save to keep this rule, or Cancel if you were only testing. The guide never creates rules automatically.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Next",
                canGoBack = true
            )
            PronunciationRulesTourPhase.SCREEN_LIST_AND_BACKUP -> TourOverlayStep(
                phaseId = phase.name,
                targetId = if (snapshot.hasRules) "pronunciation_rules_list" else "pronunciation_backup_menu",
                title = if (snapshot.hasRules) "Switches, duplicates & backups" else "JSON backup & restore",
                body = "Toggle rules on/off without deleting them, review flagged overlaps, and use ⋮ to export or import rules as JSON.",
                stepNumber = stepNum,
                totalSteps = total,
                nextButtonLabel = "Finish",
                canGoBack = stepNum > 1
            )
            PronunciationRulesTourPhase.FINISHED -> TourOverlayStep(
                phaseId = phase.name,
                targetId = null,
                title = "Walkthrough finished!",
                body = "Continue with your current view, or start over to reset uncommitted filter and editor inputs without deleting any saved rules.",
                stepNumber = total,
                totalSteps = total,
                isFinished = true,
                nextButtonLabel = null,
                canGoBack = false
            )
        }
    }
}
