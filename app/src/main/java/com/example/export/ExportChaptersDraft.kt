package com.example.export

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.prefs.RememberedExportOptions
import com.example.data.prefs.ResolvedAudioExportDefaults
import java.io.File
import java.io.FileOutputStream
import java.security.MessageDigest
import java.util.UUID
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * Distinct draft identity for the Create Audiobook wizard.
 * Prevents distinct Quick Listen scratchpads (which all have blank fileKey) or
 * different EPUBs from ever sharing draft state.
 */
enum class ExportDraftSourceKind {
    EPUB_SAF,
    EPUB_DIRECT,
    SCRATCHPAD
}

data class ExportDraftSourceKey(
    val kind: ExportDraftSourceKind,
    val stableId: String
) {
    companion object {
        fun forEpub(fileKey: String, isDirectPath: Boolean): ExportDraftSourceKey =
            ExportDraftSourceKey(
                kind = if (isDirectPath) ExportDraftSourceKind.EPUB_DIRECT else ExportDraftSourceKind.EPUB_SAF,
                stableId = fileKey
            )

        fun forScratchpad(title: String, text: String): ExportDraftSourceKey {
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(title.toByteArray(Charsets.UTF_8))
            digest.update(0)
            digest.update(text.toByteArray(Charsets.UTF_8))
            val hex = digest.digest().joinToString("") { "%02x".format(it) }
            return ExportDraftSourceKey(
                kind = ExportDraftSourceKind.SCRATCHPAD,
                stableId = "${text.length}:$hex"
            )
        }
    }
}

/**
 * Stable chapter identity used to reconcile selections and renames across reloads
 * without relying on display title alone and while preserving split-chapter hrefs.
 */
data class ExportChapterIdentity(
    val index: Int,
    val primaryHref: String,
    val allHrefsKey: String
) {
    companion object {
        fun of(chapter: SelectableExportChapter): ExportChapterIdentity =
            ExportChapterIdentity(
                index = chapter.index,
                primaryHref = chapter.href,
                allHrefsKey = chapter.hrefs.joinToString("\u0001")
            )
    }
}

/** Explicit cover selection mode, independent of whether a URI is currently readable. */
enum class ExportCoverMode {
    BOOK_COVER,
    CUSTOM_IMAGE,
    NONE;

    val includeCover: Boolean
        get() = this != NONE
}

/** Voice snapshot passed when building the immutable [ExportBatchConfig]. */
data class ExportVoiceParams(
    val enginePackage: String,
    val voiceName: String,
    val localeTag: String,
    val speechRate: Float,
    val pitch: Float,
    val multiVoiceEnabled: Boolean
)

/**
 * Single in-memory owner for Create Audiobook wizard state.
 * Kept in an Activity-scoped [ViewModel] so chapter lists, href arrays, image bytes,
 * and scratchpad text are never pushed into the saved-state Bundle.
 */
data class ExportDraftState(
    val sourceKey: ExportDraftSourceKey? = null,
    val sourceTitle: String = "",
    val sourceAuthor: String = "",
    val coverPath: String? = null,
    val step: Int = 1,
    val hasLoadedOnce: Boolean = false,
    val isLoading: Boolean = true,
    val loadError: String? = null,
    val chapters: List<SelectableExportChapter> = emptyList(),
    val needsReconciliation: Boolean = false,
    val reconciliationMessage: String? = null,
    val missingSelectedCount: Int = 0,
    val rangeSelectMode: Boolean = false,
    val rangeAnchorPos: Int = -1,
    val selectionVersion: Int = 0,
    val selectedFolderUri: String = "",
    val selectedFolderName: String = "",
    val combineM4b: Boolean = false,
    val keepMp3s: Boolean = true,
    val syncWithEpub: Boolean = false,
    val metaTitle: String = "",
    val metaAuthor: String = "",
    val metaAlbum: String = "",
    val metaNarrator: String = "LexiVoice TTS",
    val metaYear: String = "2026",
    val metaGenre: String = "Audiobook",
    val coverMode: ExportCoverMode = ExportCoverMode.BOOK_COVER,
    val customCoverTempPath: String? = null,
    val customCoverDisplayUri: String? = null,
    val customCoverError: String? = null,
    val isCopyingCover: Boolean = false,
    val isSubmitting: Boolean = false,
    val submitError: String? = null,
    val ownedRunId: String? = null,
    val ownedRunTargetUri: String? = null,
    val ownedRunTargetName: String? = null,
    val dismissedRunId: String? = null
) {
    val selectedCount: Int
        get() = chapters.count { it.isSelected }

    val selectedMinutes: Int
        get() = chapters.asSequence().filter { it.isSelected }.sumOf { it.estimatedMinutes }

    val includeCoverArt: Boolean
        get() = coverMode.includeCover

    val isCustomCoverBlocked: Boolean
        get() = coverMode == ExportCoverMode.CUSTOM_IMAGE &&
            (isCopyingCover || customCoverError != null || customCoverDisplayUri.isNullOrBlank())

    val ownedRunMatchesSelectedDestination: Boolean
        get() = ownedRunId != null &&
            (ownedRunTargetUri.isNullOrBlank() || ownedRunTargetUri == selectedFolderUri)

    val canProceedFromChapters: Boolean
        get() = !isLoading && loadError == null && !needsReconciliation && selectedCount > 0

    val canProceedFromOutput: Boolean
        get() = canProceedFromChapters && selectedFolderUri.isNotBlank() && !isCustomCoverBlocked

    val canSubmit: Boolean
        get() = canProceedFromOutput && !isSubmitting && chapters.isNotEmpty()
}

/**
 * Pure state transitions for [ExportDraftState] so initialization, reconciliation,
 * selection gestures, identity isolation, and request construction are directly unit-testable.
 */
object ExportDraftReducer {

    fun initialize(
        sourceKey: ExportDraftSourceKey,
        sourceTitle: String,
        sourceAuthor: String,
        coverPath: String?
    ): ExportDraftState {
        val isEpub = sourceKey.kind != ExportDraftSourceKind.SCRATCHPAD
        return ExportDraftState(
            sourceKey = sourceKey,
            sourceTitle = sourceTitle,
            sourceAuthor = sourceAuthor,
            coverPath = coverPath,
            step = 1,
            hasLoadedOnce = false,
            isLoading = true,
            syncWithEpub = isEpub,
            metaTitle = sourceTitle,
            metaAuthor = sourceAuthor,
            metaAlbum = sourceTitle,
            coverMode = ExportCoverMode.BOOK_COVER
        )
    }

    /**
     * Applies freshly loaded chapters idempotently:
     * - On initial load for a fresh draft, preserves the existing all-selected default.
     * - On reload for the same draft, preserves exact selection and title overrides
     *   matched uniquely by [ExportChapterIdentity]. Missing or ambiguous previously
     *   selected chapters are never silently widened or guessed; instead
     *   [ExportDraftState.needsReconciliation] is raised until the user confirms.
     */
    fun applyLoadedChapters(
        state: ExportDraftState,
        loaded: List<SelectableExportChapter>
    ): ExportDraftState {
        if (!state.hasLoadedOnce) {
            return state.copy(
                hasLoadedOnce = true,
                isLoading = false,
                loadError = if (loaded.isEmpty()) "No chapters were found in this source." else null,
                chapters = loaded,
                needsReconciliation = false,
                reconciliationMessage = null,
                missingSelectedCount = 0,
                rangeAnchorPos = -1,
                selectionVersion = state.selectionVersion + 1
            )
        }

        val previousCounts = state.chapters.groupingBy { ExportChapterIdentity.of(it) }.eachCount()
        val previousUnique = buildMap<ExportChapterIdentity, SelectableExportChapter> {
            for (chapter in state.chapters) {
                val id = ExportChapterIdentity.of(chapter)
                if (previousCounts[id] == 1) put(id, chapter)
            }
        }
        val loadedCounts = loaded.groupingBy { ExportChapterIdentity.of(it) }.eachCount()

        val matchedSelectedIds = HashSet<ExportChapterIdentity>()
        val reconciled = loaded.map { chapter ->
            val id = ExportChapterIdentity.of(chapter)
            val prev = if (loadedCounts[id] == 1) previousUnique[id] else null
            if (prev != null) {
                if (prev.isSelected) matchedSelectedIds.add(id)
                chapter.copy(
                    isSelected = prev.isSelected,
                    exportTitle = prev.exportTitle
                )
            } else {
                // Never silently widen selection to new or ambiguous chapters on reload.
                chapter.copy(isSelected = false)
            }
        }

        val previousSelectedCount = state.chapters.count { it.isSelected }
        val unmatchedSelectedCount = (previousSelectedCount - matchedSelectedIds.size).coerceAtLeast(0)
        val requiresReconciliation = unmatchedSelectedCount > 0

        return state.copy(
            isLoading = false,
            loadError = if (loaded.isEmpty()) "No chapters were found in this source." else null,
            chapters = reconciled,
            needsReconciliation = requiresReconciliation,
            missingSelectedCount = unmatchedSelectedCount,
            reconciliationMessage = if (requiresReconciliation) {
                "The book's chapters changed ($unmatchedSelectedCount previously selected chapter(s) could not be matched). Review your selection and confirm before exporting."
            } else {
                null
            },
            rangeAnchorPos = state.rangeAnchorPos.takeIf { it in reconciled.indices } ?: -1,
            selectionVersion = state.selectionVersion + 1
        )
    }

    fun applyLoadError(state: ExportDraftState, message: String): ExportDraftState =
        state.copy(
            isLoading = false,
            loadError = message.ifBlank { "Could not read chapters from this source." }
        )

    fun confirmReconciliation(state: ExportDraftState): ExportDraftState =
        state.copy(
            needsReconciliation = false,
            reconciliationMessage = null,
            missingSelectedCount = 0
        )

    fun selectAll(state: ExportDraftState): ExportDraftState {
        if (state.chapters.isEmpty()) return state
        return state.copy(
            chapters = state.chapters.map { if (it.isSelected) it else it.copy(isSelected = true) },
            needsReconciliation = false,
            reconciliationMessage = null,
            missingSelectedCount = 0,
            selectionVersion = state.selectionVersion + 1
        )
    }

    fun deselectAll(state: ExportDraftState): ExportDraftState {
        if (state.chapters.isEmpty()) return state
        return state.copy(
            chapters = state.chapters.map { if (!it.isSelected) it else it.copy(isSelected = false) },
            rangeAnchorPos = -1,
            needsReconciliation = false,
            reconciliationMessage = null,
            missingSelectedCount = 0,
            selectionVersion = state.selectionVersion + 1
        )
    }

    fun deselectFirstN(state: ExportDraftState, count: Int): ExportDraftState {
        if (count <= 0 || state.chapters.isEmpty()) return state
        val updated = state.chapters.mapIndexed { pos, chapter ->
            if (pos < count && chapter.isSelected) chapter.copy(isSelected = false) else chapter
        }
        return state.copy(
            chapters = updated,
            selectionVersion = state.selectionVersion + 1
        )
    }

    fun toggleRangeSelectMode(state: ExportDraftState): ExportDraftState =
        state.copy(
            rangeSelectMode = !state.rangeSelectMode,
            rangeAnchorPos = -1
        )

    fun tapChapter(state: ExportDraftState, pos: Int): ExportDraftState {
        if (pos !in state.chapters.indices) return state
        val updated = state.chapters.toMutableList()
        val nextAnchor: Int
        if (state.rangeSelectMode) {
            if (state.rangeAnchorPos !in state.chapters.indices) {
                nextAnchor = pos
                updated[pos] = updated[pos].copy(isSelected = true)
            } else {
                val minIdx = minOf(state.rangeAnchorPos, pos)
                val maxIdx = maxOf(state.rangeAnchorPos, pos)
                for (i in minIdx..maxIdx) {
                    if (!updated[i].isSelected) updated[i] = updated[i].copy(isSelected = true)
                }
                nextAnchor = -1
            }
        } else {
            updated[pos] = updated[pos].copy(isSelected = !updated[pos].isSelected)
            nextAnchor = state.rangeAnchorPos
        }
        return state.copy(
            chapters = updated,
            rangeAnchorPos = nextAnchor,
            selectionVersion = state.selectionVersion + 1
        )
    }

    fun applyDragRange(
        state: ExportDraftState,
        startPos: Int,
        endPos: Int,
        targetSelected: Boolean
    ): ExportDraftState {
        if (state.chapters.isEmpty()) return state
        val minIdx = minOf(startPos, endPos).coerceIn(0, state.chapters.lastIndex)
        val maxIdx = maxOf(startPos, endPos).coerceIn(0, state.chapters.lastIndex)
        val updated = state.chapters.toMutableList()
        var changed = false
        for (i in minIdx..maxIdx) {
            if (updated[i].isSelected != targetSelected) {
                updated[i] = updated[i].copy(isSelected = targetSelected)
                changed = true
            }
        }
        return if (changed) {
            state.copy(chapters = updated, selectionVersion = state.selectionVersion + 1)
        } else {
            state
        }
    }

    fun renameChapter(state: ExportDraftState, pos: Int, newTitle: String): ExportDraftState {
        if (pos !in state.chapters.indices) return state
        val updated = state.chapters.toMutableList()
        updated[pos] = updated[pos].copy(exportTitle = newTitle)
        return state.copy(
            chapters = updated,
            selectionVersion = state.selectionVersion + 1
        )
    }

    fun setIncludeCover(state: ExportDraftState, include: Boolean): ExportDraftState {
        val nextMode = if (!include) {
            ExportCoverMode.NONE
        } else if (!state.customCoverDisplayUri.isNullOrBlank() || state.customCoverError != null) {
            ExportCoverMode.CUSTOM_IMAGE
        } else {
            ExportCoverMode.BOOK_COVER
        }
        return state.copy(coverMode = nextMode)
    }

    fun selectFolder(state: ExportDraftState, uri: String, displayName: String): ExportDraftState =
        state.copy(
            selectedFolderUri = uri,
            selectedFolderName = displayName,
            submitError = null
        )

    fun useBookCover(state: ExportDraftState): ExportDraftState =
        state.copy(
            coverMode = ExportCoverMode.BOOK_COVER,
            customCoverTempPath = null,
            customCoverDisplayUri = null,
            customCoverError = null,
            isCopyingCover = false
        )

    /**
     * Resets only uncommitted wizard inputs back to Step 1 (for tour "Start over"),
     * leaving saved export runs, saved folders, and persisted history untouched.
     * Read-along sync returns to ON for EPUB sources and OFF for scratchpad.
     */
    fun resetUncommittedInputs(
        state: ExportDraftState,
        defaultFolderUri: String = "",
        defaultFolderName: String = ""
    ): ExportDraftState {
        val isEpub = state.sourceKey?.kind != ExportDraftSourceKind.SCRATCHPAD
        return state.copy(
            step = 1,
            chapters = state.chapters.map {
                it.copy(isSelected = true, exportTitle = it.originalTitle)
            },
            needsReconciliation = false,
            reconciliationMessage = null,
            missingSelectedCount = 0,
            rangeSelectMode = false,
            rangeAnchorPos = -1,
            selectionVersion = state.selectionVersion + 1,
            selectedFolderUri = defaultFolderUri,
            selectedFolderName = defaultFolderName,
            combineM4b = false,
            keepMp3s = true,
            syncWithEpub = isEpub,
            metaTitle = state.sourceTitle,
            metaAuthor = state.sourceAuthor,
            metaAlbum = state.sourceTitle,
            metaNarrator = "LexiVoice TTS",
            metaYear = "2026",
            metaGenre = "Audiobook",
            coverMode = ExportCoverMode.BOOK_COVER,
            customCoverTempPath = null,
            customCoverDisplayUri = null,
            customCoverError = null,
            isCopyingCover = false,
            submitError = null
        )
    }

    fun buildBatchConfig(
        state: ExportDraftState,
        voice: ExportVoiceParams
    ): ExportBatchConfig? {
        val key = state.sourceKey ?: return null
        if (!state.canProceedFromOutput) return null
        val chosen = state.chapters.filter { it.isSelected }
        if (chosen.isEmpty()) return null
        val fileKey = if (key.kind == ExportDraftSourceKind.SCRATCHPAD) "" else key.stableId
        val isDirectPath = key.kind == ExportDraftSourceKind.EPUB_DIRECT
        val coverOverrideUri = if (state.coverMode == ExportCoverMode.CUSTOM_IMAGE) {
            state.customCoverDisplayUri
        } else {
            null
        }
        return ExportBatchConfig(
            sourceTitle = state.sourceTitle,
            bookFileKey = fileKey,
            isDirectPath = isDirectPath,
            coverPath = state.coverPath,
            outputTreeUri = state.selectedFolderUri,
            outputFolderName = state.selectedFolderName.ifBlank { "Export Folder" },
            chapters = chosen.map {
                ExportChapterRequest(
                    index = it.index,
                    originalTitle = it.originalTitle,
                    exportTitle = it.exportTitle,
                    href = it.href,
                    hrefs = it.hrefs,
                    wordCount = it.wordCount,
                    estimatedMinutes = it.estimatedMinutes,
                    plainTextOverride = it.plainTextOverride
                )
            },
            m4aMetadata = M4aMetadataConfig(
                enabled = false,
                keepMp3Files = true,
                syncWithEpub = state.syncWithEpub,
                title = state.metaTitle,
                author = state.metaAuthor,
                album = state.metaAlbum,
                narrator = state.metaNarrator,
                year = state.metaYear,
                genre = state.metaGenre,
                includeCover = state.coverMode.includeCover,
                coverOverrideUri = coverOverrideUri
            ),
            enginePackage = voice.enginePackage,
            voiceName = voice.voiceName,
            localeTag = voice.localeTag,
            speechRate = voice.speechRate,
            pitch = voice.pitch,
            multiVoiceEnabled = voice.multiVoiceEnabled,
            sourceKey = key
        )
    }
}

/**
 * Activity-scoped ViewModel holding the Create Audiobook wizard draft across
 * configuration recreation (rotation/font scale/split screen).
 *
 * Process death: arbitrary process-death restoration is intentionally NOT supported;
 * when the process is killed, a fresh Activity starts safely at Step 1 rather than
 * showing a restored Review step with silently widened defaults.
 */
class ExportChaptersDraftViewModel : ViewModel() {

    private val _state = MutableStateFlow(ExportDraftState())
    val state: StateFlow<ExportDraftState> = _state.asStateFlow()

    private val _previewState = MutableStateFlow(ExportPreviewUiState())
    val previewState: StateFlow<ExportPreviewUiState> = _previewState.asStateFlow()

    private var loadGeneration: Int = 0
    private var loadJob: Job? = null
    private var coverGeneration: Int = 0
    private var coverCopyJob: Job? = null
    private var previewGeneration: Int = 0
    private var previewJob: Job? = null
    private var submitUnlockJob: Job? = null
    private var draftCoverDir: File? = null
    private val submittedCoverPaths = HashSet<String>()
    private var lastSubmittedConfig: ExportBatchConfig? = null
    private var appliedDefaultsSourceKey: ExportDraftSourceKey? = null

    fun ensureInitialized(
        sourceKey: ExportDraftSourceKey,
        sourceTitle: String,
        sourceAuthor: String,
        coverPath: String?,
        cacheDir: File
    ) {
        val dir = File(cacheDir, COVER_DRAFT_DIR_NAME)
        draftCoverDir = dir
        val current = _state.value
        if (current.sourceKey == sourceKey) return

        // Different source identity (e.g., Activity reused/relaunched): reset cleanly.
        cleanupTempCoverIfUnsubmitted(current.customCoverTempPath)
        pruneOrphanedCovers(dir)
        loadJob?.cancel()
        coverCopyJob?.cancel()
        previewJob?.cancel()
        submitUnlockJob?.cancel()
        loadGeneration++
        coverGeneration++
        previewGeneration++
        lastSubmittedConfig = null
        appliedDefaultsSourceKey = null
        _previewState.value = ExportPreviewUiState()
        _state.value = ExportDraftReducer.initialize(sourceKey, sourceTitle, sourceAuthor, coverPath)
    }

    fun loadChaptersIfNeeded(loader: suspend () -> List<SelectableExportChapter>) {
        val current = _state.value
        val key = current.sourceKey ?: return
        if (current.hasLoadedOnce && current.loadError == null) return
        if (loadJob?.isActive == true) return
        startLoad(key, loader)
    }

    fun reloadChapters(loader: suspend () -> List<SelectableExportChapter>) {
        val key = _state.value.sourceKey ?: return
        loadJob?.cancel()
        startLoad(key, loader)
    }

    private fun startLoad(
        expectedKey: ExportDraftSourceKey,
        loader: suspend () -> List<SelectableExportChapter>
    ) {
        val gen = ++loadGeneration
        _state.update { it.copy(isLoading = true, loadError = null) }
        loadJob = viewModelScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { loader() } }
            val latest = _state.value
            if (gen != loadGeneration || latest.sourceKey != expectedKey) return@launch
            result.onSuccess { chapters ->
                _state.update { ExportDraftReducer.applyLoadedChapters(it, chapters) }
            }.onFailure { err ->
                _state.update {
                    ExportDraftReducer.applyLoadError(
                        it,
                        err.message ?: "Could not parse chapters from this source."
                    )
                }
            }
        }
    }

    fun seedDefaultFolderIfUnset(uri: String, displayName: String) {
        if (uri.isBlank()) return
        _state.update {
            if (it.selectedFolderUri.isBlank()) {
                it.copy(selectedFolderUri = uri, selectedFolderName = displayName)
            } else {
                it
            }
        }
    }

    /**
     * Applies validated reusable defaults exactly once per fresh draft source key.
     * Preserves Read-along sync (which always defaults ON for EPUBs per Phase 2),
     * per-book metadata, chapter selections, and any user edits made during this session.
     */
    fun applyRememberedDefaultsIfFresh(
        expectedSourceKey: ExportDraftSourceKey,
        defaults: ResolvedAudioExportDefaults
    ) {
        if (appliedDefaultsSourceKey == expectedSourceKey) return
        val current = _state.value
        if (current.sourceKey != expectedSourceKey) return
        appliedDefaultsSourceKey = expectedSourceKey
        _state.update { state ->
            state.copy(
                selectedFolderUri = state.selectedFolderUri.ifBlank { defaults.folderUri },
                selectedFolderName = state.selectedFolderName.ifBlank { defaults.folderDisplayName },
                coverMode = when {
                    state.coverMode == ExportCoverMode.CUSTOM_IMAGE -> state.coverMode
                    defaults.includeBookCover -> ExportCoverMode.BOOK_COVER
                    else -> ExportCoverMode.NONE
                },
                metaNarrator = defaults.narrator,
                metaGenre = defaults.genre
            )
        }
    }

    /**
     * Resets reusable output options (folder selection, cover default, narrator, genre) back to
     * sensible first-use defaults while keeping chapter selections and Read-along sync intact.
     */
    fun resetOutputOptionsToDefaults() {
        val oldTemp = _state.value.customCoverTempPath
        coverCopyJob?.cancel()
        coverGeneration++
        _state.update {
            it.copy(
                selectedFolderUri = "",
                selectedFolderName = "",
                coverMode = ExportCoverMode.BOOK_COVER,
                customCoverTempPath = null,
                customCoverDisplayUri = null,
                customCoverError = null,
                isCopyingCover = false,
                metaNarrator = RememberedExportOptions.DEFAULT_AUDIO_NARRATOR,
                metaGenre = RememberedExportOptions.DEFAULT_AUDIO_GENRE,
                submitError = null
            )
        }
        cleanupTempCoverIfUnsubmitted(oldTemp)
    }

    fun setStep(step: Int) {
        _state.update { it.copy(step = step.coerceIn(1, 4), submitError = null) }
    }

    fun selectAll() {
        _state.update { ExportDraftReducer.selectAll(it) }
        syncPreviewWithSelection()
    }

    fun deselectAll() {
        _state.update { ExportDraftReducer.deselectAll(it) }
        syncPreviewWithSelection()
    }

    fun deselectFirstN(count: Int) {
        _state.update { ExportDraftReducer.deselectFirstN(it, count) }
        syncPreviewWithSelection()
    }

    fun toggleRangeSelectMode() {
        _state.update { ExportDraftReducer.toggleRangeSelectMode(it) }
    }

    fun tapChapter(pos: Int) {
        _state.update { ExportDraftReducer.tapChapter(it, pos) }
        syncPreviewWithSelection()
    }

    fun applyDragRange(startPos: Int, endPos: Int, targetSelected: Boolean) {
        _state.update { ExportDraftReducer.applyDragRange(it, startPos, endPos, targetSelected) }
        syncPreviewWithSelection()
    }

    fun renameChapter(pos: Int, newTitle: String) {
        _state.update { ExportDraftReducer.renameChapter(it, pos, newTitle) }
    }

    fun confirmReconciliation() {
        _state.update { ExportDraftReducer.confirmReconciliation(it) }
        syncPreviewWithSelection()
    }

    private fun syncPreviewWithSelection() {
        val firstSelected = _state.value.chapters.firstOrNull { it.isSelected }
        val newId = firstSelected?.let { ExportChapterIdentity.of(it) }
        val prevId = _previewState.value.sourceChapterIdentity
        if (newId != prevId) {
            previewJob?.cancel()
            previewGeneration++
            _previewState.value = ExportPreviewUiState()
        }
    }

    /**
     * Loads the first 1–2 nonblank speakable sentences from the first selected chapter
     * in exact export order on [Dispatchers.IO]. Protects against repeated taps, empty
     * selection, stale callbacks after selection changes, and never silently substitutes
     * a stock phrase when the chapter is empty or unreadable.
     */
    fun prepareAndSpeakPreview(
        sentenceLoader: suspend (SelectableExportChapter) -> List<String>,
        onSpeakSample: (String) -> Unit
    ) {
        if (_previewState.value.isLoading) return
        val current = _state.value
        val sourceKey = current.sourceKey ?: return
        val firstChapter = current.chapters.firstOrNull { it.isSelected }
        if (firstChapter == null) {
            _previewState.value = ExportPreviewUiState(
                errorMessage = "Select at least one chapter to preview."
            )
            return
        }
        val chapterId = ExportChapterIdentity.of(firstChapter)
        val gen = ++previewGeneration
        _previewState.value = ExportPreviewUiState(
            isLoading = true,
            previewChapterTitle = firstChapter.exportTitle,
            sourceChapterIdentity = chapterId
        )
        previewJob = viewModelScope.launch {
            val loaded = runCatching {
                withContext(Dispatchers.IO) { sentenceLoader(firstChapter) }
            }
            val latest = _state.value
            val latestFirstId = latest.chapters.firstOrNull { it.isSelected }?.let { ExportChapterIdentity.of(it) }
            if (gen != previewGeneration || latest.sourceKey != sourceKey || latestFirstId != chapterId) {
                return@launch
            }
            loaded.onSuccess { sentences ->
                when (val result = ExportPreviewHelper.buildPreviewSample(sentences)) {
                    is PreviewSampleResult.Ready -> {
                        _previewState.value = ExportPreviewUiState(
                            isLoading = false,
                            errorMessage = null,
                            previewChapterTitle = firstChapter.exportTitle,
                            previewText = result.text,
                            wasTruncated = result.wasTruncated,
                            sourceChapterIdentity = chapterId
                        )
                        onSpeakSample(result.text)
                    }
                    is PreviewSampleResult.Empty -> {
                        _previewState.value = ExportPreviewUiState(
                            isLoading = false,
                            errorMessage = result.reason,
                            previewChapterTitle = firstChapter.exportTitle,
                            sourceChapterIdentity = chapterId
                        )
                    }
                }
            }.onFailure { err ->
                _previewState.value = ExportPreviewUiState(
                    isLoading = false,
                    errorMessage = err.message ?: "Could not read the first selected chapter for preview.",
                    previewChapterTitle = firstChapter.exportTitle,
                    sourceChapterIdentity = chapterId
                )
            }
        }
    }

    fun setFolder(uri: String, displayName: String) {
        _state.update { ExportDraftReducer.selectFolder(it, uri, displayName) }
    }

    fun setCombineM4b(enabled: Boolean) {
        // M4B creation is retired (F01); keep MP3-only regardless of legacy callers.
        _state.update { it.copy(combineM4b = false, keepMp3s = true) }
    }

    fun setKeepMp3s(enabled: Boolean) {
        // M4B creation is retired (F01); MP3 output is always kept.
        _state.update { it.copy(combineM4b = false, keepMp3s = true) }
    }

    fun setSyncWithEpub(enabled: Boolean) {
        _state.update { it.copy(syncWithEpub = enabled) }
    }

    fun setMetaTitle(value: String) = _state.update { it.copy(metaTitle = value) }
    fun setMetaAuthor(value: String) = _state.update { it.copy(metaAuthor = value) }
    fun setMetaAlbum(value: String) = _state.update { it.copy(metaAlbum = value) }
    fun setMetaNarrator(value: String) = _state.update { it.copy(metaNarrator = value) }
    fun setMetaYear(value: String) = _state.update { it.copy(metaYear = value) }
    fun setMetaGenre(value: String) = _state.update { it.copy(metaGenre = value) }

    fun setIncludeCover(include: Boolean) {
        _state.update { ExportDraftReducer.setIncludeCover(it, include) }
    }

    fun useBookCover() {
        val oldTemp = _state.value.customCoverTempPath
        coverCopyJob?.cancel()
        coverGeneration++
        _state.update { ExportDraftReducer.useBookCover(it) }
        cleanupTempCoverIfUnsubmitted(oldTemp)
    }

    /**
     * Copies a picked cover image into an app-private managed temp file so configuration
     * recreation and transient picker URI permission loss do not drop the chosen image.
     * Never silently falls back to the book cover if copying fails.
     */
    fun importCustomCover(context: Context, pickedUri: Uri) {
        val appContext = context.applicationContext
        val dir = File(appContext.cacheDir, COVER_DRAFT_DIR_NAME).apply { mkdirs() }
        draftCoverDir = dir
        val gen = ++coverGeneration
        val oldTemp = _state.value.customCoverTempPath
        coverCopyJob?.cancel()
        _state.update {
            it.copy(
                coverMode = ExportCoverMode.CUSTOM_IMAGE,
                isCopyingCover = true,
                customCoverError = null,
                submitError = null
            )
        }
        coverCopyJob = viewModelScope.launch {
            val copyResult: Result<File> = runCatching {
                withContext(Dispatchers.IO) {
                    val dest = File(dir, "$COVER_DRAFT_PREFIX${UUID.randomUUID()}.img")
                    try {
                    val input = appContext.contentResolver.openInputStream(pickedUri)
                        ?: throw IllegalStateException("Could not open selected image.")
                    var totalBytes = 0L
                    input.use { src ->
                        FileOutputStream(dest).use { out ->
                            val buf = ByteArray(16 * 1024)
                            while (true) {
                                val read = src.read(buf)
                                if (read <= 0) break
                                totalBytes += read
                                if (totalBytes > MAX_COVER_BYTES) {
                                    throw IllegalStateException("Selected image is too large (max 25 MB).")
                                }
                                out.write(buf, 0, read)
                            }
                            out.flush()
                        }
                    }
                    if (totalBytes <= 0L) {
                        throw IllegalStateException("Selected image is empty.")
                    }
                    dest
                    } catch (t: Throwable) {
                        safeDeleteManagedFile(dest, dir)
                        throw t
                    }
                }
            }

            if (gen != coverGeneration) {
                copyResult.getOrNull()?.let { safeDeleteManagedFile(it, dir) }
                return@launch
            }

            copyResult.onSuccess { dest ->
                cleanupTempCoverIfUnsubmitted(oldTemp)
                _state.update {
                    it.copy(
                        coverMode = ExportCoverMode.CUSTOM_IMAGE,
                        customCoverTempPath = dest.absolutePath,
                        customCoverDisplayUri = Uri.fromFile(dest).toString(),
                        customCoverError = null,
                        isCopyingCover = false
                    )
                }
            }.onFailure { err ->
                cleanupTempCoverIfUnsubmitted(oldTemp)
                _state.update {
                    it.copy(
                        coverMode = ExportCoverMode.CUSTOM_IMAGE,
                        customCoverTempPath = null,
                        customCoverDisplayUri = null,
                        customCoverError = err.message
                            ?: "Selected cover image could not be loaded. Choose another image, or switch to the book's cover or no cover.",
                        isCopyingCover = false
                    )
                }
            }
        }
    }

    /**
     * Re-checks the chosen custom cover file before submission without falling back
     * to the book's cover.
     */
    fun verifySelectedCoverAccessible(): Boolean {
        val current = _state.value
        if (current.coverMode != ExportCoverMode.CUSTOM_IMAGE) return true
        if (current.isCopyingCover) return false
        val path = current.customCoverTempPath
        val file = path?.let { File(it) }
        val readable = file != null && file.isFile && file.canRead() && file.length() > 0L
        if (!readable) {
            _state.update {
                it.copy(
                    customCoverDisplayUri = null,
                    customCoverError = "Your chosen cover image is no longer accessible. Pick it again, or choose the book's cover or no cover."
                )
            }
        }
        return readable
    }

    /**
     * Atomically guards against duplicate submission, validates draft + custom cover,
     * builds one immutable [ExportBatchConfig], and invokes [startExport].
     */
    fun trySubmitExport(
        voice: ExportVoiceParams,
        startExport: (ExportBatchConfig) -> ExportReservationResult
    ): Boolean {
        val current = _state.value
        if (current.isSubmitting) return false
        if (!verifySelectedCoverAccessible()) return false
        val validated = _state.value
        val config = ExportDraftReducer.buildBatchConfig(validated, voice) ?: return false

        _state.update { it.copy(isSubmitting = true, submitError = null) }
        val submittedCover = if (validated.coverMode == ExportCoverMode.CUSTOM_IMAGE) {
            validated.customCoverTempPath
        } else {
            null
        }
        if (submittedCover != null) {
            submittedCoverPaths.add(submittedCover)
        }
        return try {
            when (val result = startExport(config)) {
                is ExportReservationResult.Accepted -> {
                    val accepted = result.config
                    lastSubmittedConfig = accepted
                    // Stay on Step 4 so a rapid double-tap on Start export can never fall
                    // through to a chapter row on Step 1 (F03).
                    _state.update {
                        it.copy(
                            ownedRunId = accepted.runId,
                            ownedRunTargetUri = accepted.outputTreeUri,
                            ownedRunTargetName = accepted.outputFolderName,
                            dismissedRunId = null,
                            submitError = null
                        )
                    }
                    // Safety release if the service doesn't flip ExportStateHolder.isRunning promptly.
                    submitUnlockJob?.cancel()
                    submitUnlockJob = viewModelScope.launch {
                        delay(SUBMIT_LOCK_TIMEOUT_MS)
                        _state.update { it.copy(isSubmitting = false) }
                    }
                    true
                }
                is ExportReservationResult.RejectedBusy -> {
                    if (submittedCover != null) submittedCoverPaths.remove(submittedCover)
                    val titleSuffix = result.activeTitle?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            submitError = "Another export is already running$titleSuffix. Wait for it to finish or cancel it in Recent exports."
                        )
                    }
                    false
                }
                is ExportReservationResult.RejectedInvalid -> {
                    if (submittedCover != null) submittedCoverPaths.remove(submittedCover)
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            submitError = result.reason.ifBlank { "Could not start audiobook export." }
                        )
                    }
                    false
                }
            }
        } catch (t: Throwable) {
            if (submittedCover != null) submittedCoverPaths.remove(submittedCover)
            _state.update {
                it.copy(
                    isSubmitting = false,
                    submitError = t.message ?: "Could not start audiobook export."
                )
            }
            false
        }
    }

    fun hasRetryableSubmission(): Boolean = lastSubmittedConfig != null

    /**
     * Submits a prebuilt/evaluated targeted retry or full-restart [ExportBatchConfig]
     * under the same atomic submission lock as [trySubmitExport].
     */
    fun submitRetryConfig(
        config: ExportBatchConfig,
        startExport: (ExportBatchConfig) -> ExportReservationResult
    ): Boolean {
        val current = _state.value
        if (current.isSubmitting) return false
        val overrideUri = config.m4aMetadata.coverOverrideUri
        if (!overrideUri.isNullOrBlank() && overrideUri.startsWith("file://")) {
            val path = Uri.parse(overrideUri).path
            val file = path?.let { File(it) }
            if (file == null || !file.isFile || !file.canRead() || file.length() <= 0L) {
                _state.update {
                    it.copy(
                        submitError = "The custom cover file from the previous run is no longer available. Review and pick a cover before retrying."
                    )
                }
                return false
            }
        }
        _state.update { it.copy(isSubmitting = true, submitError = null) }
        val normalizedConfig = config.copy(
            runId = "",
            m4aMetadata = config.m4aMetadata.normalizedMp3Only()
        )
        return try {
            when (val result = startExport(normalizedConfig)) {
                is ExportReservationResult.Accepted -> {
                    val accepted = result.config
                    lastSubmittedConfig = accepted
                    _state.update {
                        it.copy(
                            ownedRunId = accepted.runId,
                            ownedRunTargetUri = accepted.outputTreeUri,
                            ownedRunTargetName = accepted.outputFolderName,
                            dismissedRunId = null,
                            submitError = null
                        )
                    }
                    submitUnlockJob?.cancel()
                    submitUnlockJob = viewModelScope.launch {
                        delay(SUBMIT_LOCK_TIMEOUT_MS)
                        _state.update { it.copy(isSubmitting = false) }
                    }
                    true
                }
                is ExportReservationResult.RejectedBusy -> {
                    val titleSuffix = result.activeTitle?.takeIf { it.isNotBlank() }?.let { " ($it)" }.orEmpty()
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            submitError = "Another export is already running$titleSuffix. Wait for it to finish or cancel it in Recent exports."
                        )
                    }
                    false
                }
                is ExportReservationResult.RejectedInvalid -> {
                    _state.update {
                        it.copy(
                            isSubmitting = false,
                            submitError = result.reason.ifBlank { "Could not retry audiobook export." }
                        )
                    }
                    false
                }
            }
        } catch (t: Throwable) {
            _state.update {
                it.copy(
                    isSubmitting = false,
                    submitError = t.message ?: "Could not retry audiobook export."
                )
            }
            false
        }
    }

    /**
     * Reruns the last validated [ExportBatchConfig] from the start as a brand-new run
     * (never claims resume from a failed chapter). Guards against duplicate taps and busy state.
     */
    fun retryLastSubmittedExport(startExport: (ExportBatchConfig) -> ExportReservationResult): Boolean {
        val config = lastSubmittedConfig ?: return false
        return submitRetryConfig(config, startExport)
    }

    fun dismissTerminalRun(runId: String) {
        if (runId.isBlank()) return
        _state.update { it.copy(dismissedRunId = runId) }
    }

    /**
     * Resets only uncommitted wizard inputs back to Step 1 without touching persisted runs,
     * saved folders, or already submitted exports.
     */
    fun resetDraftForTourStartOver(
        defaultFolderUri: String = "",
        defaultFolderName: String = ""
    ) {
        val current = _state.value
        cleanupTempCoverIfUnsubmitted(current.customCoverTempPath)
        coverCopyJob?.cancel()
        previewJob?.cancel()
        coverGeneration++
        previewGeneration++
        _previewState.value = ExportPreviewUiState()
        _state.update {
            ExportDraftReducer.resetUncommittedInputs(
                state = it,
                defaultFolderUri = defaultFolderUri,
                defaultFolderName = defaultFolderName
            )
        }
    }

    /** Resets the wizard cleanly for a brand-new export while keeping already-submitted covers alive and leaving global runner state untouched. */
    fun resetForCreateAnother(loader: suspend () -> List<SelectableExportChapter>) {
        val current = _state.value
        val key = current.sourceKey ?: return
        cleanupTempCoverIfUnsubmitted(current.customCoverTempPath)
        loadJob?.cancel()
        coverCopyJob?.cancel()
        previewJob?.cancel()
        submitUnlockJob?.cancel()
        loadGeneration++
        coverGeneration++
        previewGeneration++
        lastSubmittedConfig = null
        appliedDefaultsSourceKey = null
        _previewState.value = ExportPreviewUiState()
        _state.value = ExportDraftReducer.initialize(
            sourceKey = key,
            sourceTitle = current.sourceTitle,
            sourceAuthor = current.sourceAuthor,
            coverPath = current.coverPath
        )
        startLoad(key, loader)
    }

    fun onExportStateObserved(state: ExportProgressState) {
        val owned = _state.value.ownedRunId
        val matchesOwned = owned != null && state.runId == owned
        if (matchesOwned && (state.isRunning || state.isCompleted || state.isCancelled || state.errorMessage != null)) {
            submitUnlockJob?.cancel()
            if (_state.value.isSubmitting) {
                _state.update { it.copy(isSubmitting = false) }
            }
        }
    }

    override fun onCleared() {
        loadJob?.cancel()
        coverCopyJob?.cancel()
        previewJob?.cancel()
        submitUnlockJob?.cancel()
        cleanupTempCoverIfUnsubmitted(_state.value.customCoverTempPath)
        super.onCleared()
    }

    private fun cleanupTempCoverIfUnsubmitted(path: String?) {
        if (path.isNullOrBlank()) return
        if (path in submittedCoverPaths) return
        val dir = draftCoverDir ?: return
        safeDeleteManagedFile(File(path), dir)
    }

    private fun pruneOrphanedCovers(dir: File) {
        if (!dir.isDirectory) return
        val cutoff = System.currentTimeMillis() - ORPHAN_COVER_MAX_AGE_MS
        runCatching {
            dir.listFiles()?.forEach { candidate ->
                if (candidate.isFile &&
                    candidate.name.startsWith(COVER_DRAFT_PREFIX) &&
                    candidate.absolutePath !in submittedCoverPaths &&
                    candidate.lastModified() < cutoff
                ) {
                    safeDeleteManagedFile(candidate, dir)
                }
            }
        }
    }

    private fun safeDeleteManagedFile(file: File, dir: File) {
        runCatching {
            val dirPath = dir.canonicalPath
            val parentPath = file.parentFile?.canonicalPath
            if (parentPath == dirPath && file.name.startsWith(COVER_DRAFT_PREFIX) && file.exists()) {
                file.delete()
            }
        }
    }

    companion object {
        private const val COVER_DRAFT_DIR_NAME = "export_cover_drafts"
        private const val COVER_DRAFT_PREFIX = "draft_cover_"
        private const val MAX_COVER_BYTES = 25L * 1024L * 1024L
        private const val ORPHAN_COVER_MAX_AGE_MS = 24L * 60L * 60L * 1000L
        private const val SUBMIT_LOCK_TIMEOUT_MS = 2_000L
    }
}
