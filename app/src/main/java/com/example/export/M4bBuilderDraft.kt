package com.example.export

import android.content.Context
import android.net.Uri
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.db.AudiobookEntity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

/** Distinguishes a known indexed folder audiobook from unlinked user-picked audio. */
enum class M4bSourceKind {
    NONE,
    LINKED_AUDIOBOOK,
    RAW_PICKED_FILES,
    RAW_SAF_FOLDER
}

/** Explicit cover choice retained across steps and configuration changes. */
enum class M4bCoverMode {
    ORIGINAL,
    CUSTOM,
    NONE
}

/** Immutable in-memory draft for the Studio M4B Builder wizard. */
data class M4bBuilderDraftState(
    val step: Int = 1,
    val sourceKind: M4bSourceKind = M4bSourceKind.NONE,
    val sourceAudiobookId: Long? = null,
    val sourceAudiobookFileUri: String = "",
    val sourceAudiobookTitle: String = "",
    val sourceAudiobook: AudiobookEntity? = null,
    val sourceCoverPath: String? = null,
    val sourceValidationError: String? = null,
    val isValidatingSource: Boolean = false,
    val chapters: List<M4bCompileChapterItem> = emptyList(),
    val bookTitle: String = "",
    val author: String = "",
    val narrator: String = "",
    val year: String = "",
    val coverMode: M4bCoverMode = M4bCoverMode.ORIGINAL,
    val customCoverTempPath: String? = null,
    val customCoverDisplayName: String? = null,
    val customCoverError: String? = null,
    val isCopyingCover: Boolean = false,
    val deleteSourceMp3s: Boolean = false,
    val destFolderUri: String = "",
    val destIsDirect: Boolean = false,
    val destDisplayLabel: String = "",
    val needsFolderPick: Boolean = false,
    val destValidationError: String? = null,
    val isValidatingDestination: Boolean = false,
    val seedRevision: Int = 0
) {
    val selectedCount: Int
        get() = chapters.count { it.isSelected }

    val includeCover: Boolean
        get() = coverMode != M4bCoverMode.NONE

    val sourceIdentityLabel: String
        get() = when (sourceKind) {
            M4bSourceKind.LINKED_AUDIOBOOK -> "Library folder audiobook (linked)"
            M4bSourceKind.RAW_SAF_FOLDER -> "Picked folder (unlinked)"
            M4bSourceKind.RAW_PICKED_FILES -> "Picked audio files (unlinked)"
            M4bSourceKind.NONE -> "No source selected"
        }
}

data class M4bSubmitEligibility(
    val canBuild: Boolean,
    val canDeleteSources: Boolean,
    val blockingReason: String? = null
)

/**
 * Pure, JVM-testable rules for chapter editing, source/destination gating,
 * and exact [M4bCompileRequest] assembly.
 */
object M4bBuilderDraftLogic {

    fun toggleChapter(
        chapters: List<M4bCompileChapterItem>,
        index: Int
    ): List<M4bCompileChapterItem> {
        if (index !in chapters.indices) return chapters
        val copy = chapters.toMutableList()
        copy[index] = copy[index].copy(isSelected = !copy[index].isSelected)
        return copy
    }

    fun moveChapter(
        chapters: List<M4bCompileChapterItem>,
        from: Int,
        to: Int
    ): List<M4bCompileChapterItem> {
        if (from !in chapters.indices || to !in chapters.indices || from == to) return chapters
        val copy = chapters.toMutableList()
        val moved = copy.removeAt(from)
        copy.add(to, moved)
        return copy
    }

    fun renameChapter(
        chapters: List<M4bCompileChapterItem>,
        index: Int,
        title: String
    ): List<M4bCompileChapterItem> {
        if (index !in chapters.indices) return chapters
        val copy = chapters.toMutableList()
        copy[index] = copy[index].copy(title = title)
        return copy
    }

    fun setAllSelected(
        chapters: List<M4bCompileChapterItem>,
        selected: Boolean
    ): List<M4bCompileChapterItem> = chapters.map { it.copy(isSelected = selected) }

    fun validateSubmitEligibility(
        state: M4bBuilderDraftState,
        isCompileRunning: Boolean
    ): M4bSubmitEligibility {
        val sourceValid = when (state.sourceKind) {
            M4bSourceKind.NONE -> false
            M4bSourceKind.LINKED_AUDIOBOOK -> {
                state.sourceAudiobookId != null &&
                    state.sourceAudiobook != null &&
                    state.sourceAudiobook.id == state.sourceAudiobookId &&
                    state.sourceValidationError == null
            }
            M4bSourceKind.RAW_PICKED_FILES,
            M4bSourceKind.RAW_SAF_FOLDER -> state.sourceValidationError == null
        }

        val destValid = state.destFolderUri.isNotBlank() && state.destValidationError == null
        val customCoverReadable = state.coverMode != M4bCoverMode.CUSTOM ||
            (!state.customCoverTempPath.isNullOrBlank() && state.customCoverError == null)
        val hasChapters = state.selectedCount > 0

        val canDeleteSources = sourceValid && destValid && hasChapters &&
            !state.isValidatingSource && !state.isValidatingDestination

        val blockingReason = when {
            isCompileRunning -> "Another M4B build is currently running."
            state.sourceKind == M4bSourceKind.NONE -> "Add at least one audio file to continue."
            state.sourceValidationError != null -> state.sourceValidationError
            state.sourceKind == M4bSourceKind.LINKED_AUDIOBOOK &&
                (state.sourceAudiobook == null || state.sourceAudiobook.id != state.sourceAudiobookId) ->
                "The original library audiobook could not be verified. Re-select the source before building."
            !hasChapters -> "Select at least one chapter to build."
            state.destFolderUri.isBlank() -> "Choose an output folder to build."
            state.destValidationError != null -> state.destValidationError
            !customCoverReadable -> state.customCoverError
                ?: "The selected custom cover image could not be read. Choose another image or keep the original cover."
            state.isValidatingSource || state.isValidatingDestination -> "Verifying selected files and output folder…"
            else -> null
        }

        return M4bSubmitEligibility(
            canBuild = blockingReason == null,
            canDeleteSources = canDeleteSources,
            blockingReason = blockingReason
        )
    }

    /**
     * Assembles the exact [M4bCompileRequest] from [state] and [resolvedSource].
     *
     * Returns `null` if a `LINKED_AUDIOBOOK` source cannot be matched by exact ID
     * (never falls through to unlinked raw compile semantics!).
     */
    fun assembleCompileRequest(
        state: M4bBuilderDraftState,
        resolvedSource: AudiobookEntity? = state.sourceAudiobook,
        coverOverrideUriString: String? = state.customCoverTempPath
            ?.takeIf { state.coverMode == M4bCoverMode.CUSTOM }
            ?.let { path -> File(path).toURI().toString() }
    ): M4bCompileRequest? {
        val chosen = state.chapters.filter { it.isSelected }
        if (chosen.isEmpty() || state.destFolderUri.isBlank()) return null

        val verifiedSource: AudiobookEntity? = when (state.sourceKind) {
            M4bSourceKind.NONE -> return null
            M4bSourceKind.LINKED_AUDIOBOOK -> {
                val expectedId = state.sourceAudiobookId ?: return null
                if (resolvedSource == null || resolvedSource.id != expectedId) return null
                resolvedSource
            }
            M4bSourceKind.RAW_PICKED_FILES,
            M4bSourceKind.RAW_SAF_FOLDER -> null
        }

        if (state.coverMode == M4bCoverMode.CUSTOM && coverOverrideUriString.isNullOrBlank()) {
            return null
        }

        val eligibility = validateSubmitEligibility(
            state = state.copy(sourceAudiobook = verifiedSource),
            isCompileRunning = false
        )
        val safeDelete = state.deleteSourceMp3s && eligibility.canDeleteSources

        val trimmedTitle = state.bookTitle.trim()
        return M4bCompileRequest(
            sourceAudiobook = verifiedSource,
            targetFolderUri = state.destFolderUri,
            isDirectFolder = state.destIsDirect,
            chapters = chosen,
            metadata = M4aMetadataConfig(
                enabled = true,
                keepMp3Files = !safeDelete,
                syncWithEpub = true,
                title = trimmedTitle.ifBlank { "Audiobook" },
                author = state.author.trim().ifBlank { "Unknown Author" },
                album = trimmedTitle,
                narrator = state.narrator.trim().ifBlank { "LexiVoice" },
                year = state.year.trim(),
                genre = "Audiobook",
                includeCover = state.coverMode != M4bCoverMode.NONE,
                coverOverrideUri = if (state.coverMode == M4bCoverMode.CUSTOM) coverOverrideUriString else null
            ),
            coverPath = state.sourceCoverPath,
            deleteSourceMp3s = safeDelete
        )
    }
}

/**
 * Lifecycle-safe in-memory draft holder for the Studio M4B Builder wizard.
 *
 * Replaces `ChapterListSaver` (Bundle-limited for large 1,000–5,000 chapter lists) and
 * plain `remember` fields for `sourceAudiobook`, `sourceCoverPath`, `needsFolderPick`,
 * and `customCoverUri` so configuration changes never drop source identity or EPUB linkage.
 *
 * Note: like Task 01/03, this survives rotation and normal screen recreation but does not
 * persist across full OS process death.
 */
class M4bBuilderDraftViewModel : ViewModel() {

    private val _state = MutableStateFlow(M4bBuilderDraftState())
    val state: StateFlow<M4bBuilderDraftState> = _state.asStateFlow()

    private val protectedTempPaths = mutableSetOf<String>()
    private var initializedCacheDir = false

    fun ensureCachePruned(cacheDir: File) {
        if (initializedCacheDir) return
        initializedCacheDir = true
        pruneStaleCovers(File(cacheDir, COVER_CACHE_SUBDIR))
    }

    fun setStep(step: Int) {
        _state.update { it.copy(step = step.coerceIn(1, 4)) }
    }

    fun applySeed(
        sourceKind: M4bSourceKind,
        sourceAudiobook: AudiobookEntity?,
        chapters: List<M4bCompileChapterItem>,
        initialTitle: String,
        initialAuthor: String,
        initialNarrator: String,
        initialYear: String,
        coverPath: String?,
        targetFolderUri: String,
        isDirectFolder: Boolean,
        needsFolderPick: Boolean,
        displayLabel: String,
        targetStep: Int
    ) {
        val oldCover = _state.value.customCoverTempPath
        if (oldCover != null) deleteIfUnprotected(oldCover)
        _state.update { cur ->
            M4bBuilderDraftState(
                step = targetStep.coerceIn(1, 4),
                sourceKind = sourceKind,
                sourceAudiobookId = sourceAudiobook?.id,
                sourceAudiobookFileUri = sourceAudiobook?.fileUri.orEmpty(),
                sourceAudiobookTitle = sourceAudiobook?.title.orEmpty(),
                sourceAudiobook = sourceAudiobook,
                sourceCoverPath = coverPath,
                sourceValidationError = null,
                isValidatingSource = false,
                chapters = chapters,
                bookTitle = initialTitle,
                author = initialAuthor,
                narrator = initialNarrator,
                year = initialYear,
                coverMode = M4bCoverMode.ORIGINAL,
                customCoverTempPath = null,
                customCoverDisplayName = null,
                customCoverError = null,
                isCopyingCover = false,
                deleteSourceMp3s = false,
                destFolderUri = targetFolderUri,
                destIsDirect = isDirectFolder,
                destDisplayLabel = displayLabel,
                needsFolderPick = needsFolderPick,
                destValidationError = null,
                isValidatingDestination = false,
                seedRevision = cur.seedRevision + 1
            )
        }
    }

    fun toggleChapter(index: Int) {
        _state.update { it.copy(chapters = M4bBuilderDraftLogic.toggleChapter(it.chapters, index)) }
    }

    fun moveChapter(from: Int, to: Int) {
        _state.update { it.copy(chapters = M4bBuilderDraftLogic.moveChapter(it.chapters, from, to)) }
    }

    fun renameChapter(index: Int, title: String) {
        _state.update { it.copy(chapters = M4bBuilderDraftLogic.renameChapter(it.chapters, index, title)) }
    }

    fun setAllChaptersSelected(selected: Boolean) {
        _state.update { it.copy(chapters = M4bBuilderDraftLogic.setAllSelected(it.chapters, selected)) }
    }

    fun updateTitle(value: String) = _state.update { it.copy(bookTitle = value) }
    fun updateAuthor(value: String) = _state.update { it.copy(author = value) }
    fun updateYear(value: String) = _state.update { it.copy(year = value) }
    fun updateNarrator(value: String) = _state.update { it.copy(narrator = value) }

    fun setIncludeCover(enabled: Boolean) {
        _state.update { cur ->
            val nextMode = when {
                !enabled -> M4bCoverMode.NONE
                !cur.customCoverTempPath.isNullOrBlank() -> M4bCoverMode.CUSTOM
                else -> M4bCoverMode.ORIGINAL
            }
            cur.copy(coverMode = nextMode)
        }
    }

    fun clearCustomCover() {
        val oldPath = _state.value.customCoverTempPath
        if (oldPath != null) deleteIfUnprotected(oldPath)
        _state.update {
            it.copy(
                coverMode = M4bCoverMode.ORIGINAL,
                customCoverTempPath = null,
                customCoverDisplayName = null,
                customCoverError = null,
                isCopyingCover = false
            )
        }
    }

    fun setDeleteSourceMp3s(checked: Boolean) {
        _state.update { cur ->
            val eligibility = M4bBuilderDraftLogic.validateSubmitEligibility(cur, isCompileRunning = false)
            cur.copy(deleteSourceMp3s = checked && eligibility.canDeleteSources)
        }
    }

    fun setOutputFolder(uriString: String, isDirect: Boolean, displayLabel: String) {
        _state.update {
            it.copy(
                destFolderUri = uriString,
                destIsDirect = isDirect,
                destDisplayLabel = displayLabel,
                needsFolderPick = uriString.isBlank(),
                destValidationError = null
            )
        }
    }

    fun importCustomCover(context: Context, uri: Uri, displayName: String?) {
        val appContext = context.applicationContext
        val previousPath = _state.value.customCoverTempPath
        _state.update { it.copy(isCopyingCover = true, customCoverError = null) }
        viewModelScope.launch {
            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(appContext.cacheDir, COVER_CACHE_SUBDIR).apply { mkdirs() }
                    val target = File(dir, "m4b_cover_${UUID.randomUUID()}.img")
                    val input = appContext.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Could not open the selected cover image.")
                    input.use { stream ->
                        target.outputStream().use { out -> stream.copyTo(out, 32 * 1024) }
                    }
                    if (target.length() == 0L) {
                        runCatching { target.delete() }
                        throw IllegalStateException("The selected cover image file is empty.")
                    }
                    target.absolutePath to (displayName?.takeIf { it.isNotBlank() } ?: "Custom cover")
                }
            }
            result.onSuccess { (path, name) ->
                if (previousPath != null && previousPath != path) {
                    deleteIfUnprotected(previousPath)
                }
                _state.update {
                    it.copy(
                        coverMode = M4bCoverMode.CUSTOM,
                        customCoverTempPath = path,
                        customCoverDisplayName = name,
                        customCoverError = null,
                        isCopyingCover = false
                    )
                }
            }.onFailure { err ->
                _state.update {
                    it.copy(
                        customCoverError = err.message ?: "Could not read the selected cover image.",
                        isCopyingCover = false
                    )
                }
            }
        }
    }

    /**
     * Revalidates linked source identity by exact ID, custom cover file readability,
     * and output folder write access. Never substitutes a same-named audiobook or
     * drops a linked source down to raw unlinked compilation.
     */
    fun revalidate(
        context: Context,
        lookupAudiobookById: suspend (Long) -> AudiobookEntity?,
        onComplete: (M4bBuilderDraftState) -> Unit = {}
    ) {
        val snapshot = _state.value
        val appContext = context.applicationContext
        _state.update {
            it.copy(
                isValidatingSource = snapshot.sourceKind == M4bSourceKind.LINKED_AUDIOBOOK,
                isValidatingDestination = snapshot.destFolderUri.isNotBlank()
            )
        }
        viewModelScope.launch {
            var resolvedSource: AudiobookEntity? = snapshot.sourceAudiobook
            var sourceError: String? = null
            if (snapshot.sourceKind == M4bSourceKind.LINKED_AUDIOBOOK) {
                val expectedId = snapshot.sourceAudiobookId
                if (expectedId == null) {
                    resolvedSource = null
                    sourceError = "The library audiobook reference is missing. Re-select the source folder."
                } else {
                    val found = withContext(Dispatchers.IO) {
                        runCatching { lookupAudiobookById(expectedId) }.getOrNull()
                    }
                    when {
                        found == null -> {
                            resolvedSource = null
                            sourceError = "The original library audiobook (ID $expectedId) is no longer in your library. Re-select a source folder to continue."
                        }
                        snapshot.sourceAudiobookFileUri.isNotBlank() && found.fileUri != snapshot.sourceAudiobookFileUri -> {
                            resolvedSource = null
                            sourceError = "The original library audiobook path changed. Re-select it to avoid linking the wrong files."
                        }
                        else -> {
                            resolvedSource = found
                            sourceError = null
                        }
                    }
                }
            }

            var coverError: String? = null
            if (snapshot.coverMode == M4bCoverMode.CUSTOM) {
                val path = snapshot.customCoverTempPath
                val ok = !path.isNullOrBlank() && withContext(Dispatchers.IO) {
                    val file = File(path)
                    file.isFile && file.length() > 0L
                }
                if (!ok) {
                    coverError = "Selected cover image can no longer be read. Choose another image or keep the original cover."
                }
            }

            var destError: String? = null
            if (snapshot.destFolderUri.isNotBlank()) {
                val accessible = withContext(Dispatchers.IO) {
                    checkFolderWritable(appContext, snapshot.destFolderUri, snapshot.destIsDirect)
                }
                if (!accessible) {
                    destError = "Output folder permission expired or the folder is unavailable. Choose an output folder again."
                }
            }

            var updated = _state.value
            _state.update { cur ->
                val safeDelete = if (sourceError != null || destError != null) false else cur.deleteSourceMp3s
                cur.copy(
                    sourceAudiobook = if (cur.sourceKind == M4bSourceKind.LINKED_AUDIOBOOK) resolvedSource else null,
                    sourceValidationError = sourceError,
                    isValidatingSource = false,
                    customCoverError = coverError,
                    destValidationError = destError,
                    isValidatingDestination = false,
                    deleteSourceMp3s = safeDelete
                ).also { updated = it }
            }
            onComplete(updated)
        }
    }

    fun markTempCoverSubmitted(path: String?) {
        if (!path.isNullOrBlank()) {
            synchronized(protectedTempPaths) { protectedTempPaths.add(path) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        _state.value.customCoverTempPath?.let { deleteIfUnprotected(it) }
    }

    private fun deleteIfUnprotected(path: String) {
        val protected = synchronized(protectedTempPaths) { path in protectedTempPaths }
        if (!protected) {
            runCatching { File(path).delete() }
        }
    }

    companion object {
        private const val COVER_CACHE_SUBDIR = "m4b_builder_covers"
        private const val STALE_AGE_MS = 24L * 60L * 60L * 1000L

        private fun checkFolderWritable(context: Context, uriString: String, isDirect: Boolean): Boolean {
            return runCatching {
                if (isDirect) {
                    val dir = File(uriString)
                    (dir.isDirectory && dir.canWrite()) || (!dir.exists() && dir.parentFile?.canWrite() == true)
                } else {
                    val doc = DocumentFile.fromTreeUri(context, Uri.parse(uriString))
                    doc != null && doc.exists() && doc.canWrite()
                }
            }.getOrDefault(false)
        }

        private fun pruneStaleCovers(dir: File) {
            if (!dir.isDirectory) return
            val cutoff = System.currentTimeMillis() - STALE_AGE_MS
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() < cutoff) {
                    runCatching { file.delete() }
                }
            }
        }
    }
}
