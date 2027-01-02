package com.example.export

import android.content.Context
import android.net.Uri
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.prefs.RememberedExportOptions
import com.example.data.prefs.ResolvedEpubExportDefaults
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID

enum class EditedEpubCoverMode {
    ORIGINAL,
    CUSTOM
}

data class EditedEpubDraftState(
    val initializedForBookId: Long? = null,
    val initializedForFileKey: String = "",
    val step: Int = 1,
    val applyRules: Boolean = true,
    val title: String = "",
    val subtitle: String = "",
    val author: String = "",
    val language: String = "",
    val series: String = "",
    val seriesIndex: String = "",
    val publisher: String = "",
    val date: String = "",
    val identifier: String = "",
    val rights: String = "",
    val synopsis: String = "",
    val subjects: List<String> = emptyList(),
    val subjectDraft: String = "",
    val showMoreDetails: Boolean = false,
    val coverMode: EditedEpubCoverMode = EditedEpubCoverMode.ORIGINAL,
    val customCoverTempPath: String? = null,
    val customCoverMime: String? = null,
    val customCoverName: String? = null,
    val customCoverError: String? = null,
    val isCopyingCover: Boolean = false,
    val checkMode: String = EditedEpubCheckMode.BUILTIN,
    val epubCheckDownloading: Boolean = false,
    val downloadProgress: Float = 0f,
    val downloadFailed: Boolean = false,
    val downloadErrorMessage: String? = null,
    val destinationUriString: String? = null,
    val destinationName: String = "",
    val destinationError: String? = null
)

/**
 * Lifecycle-safe draft holder for the edited EPUB export wizard (per book).
 *
 * Keeps all 12 metadata fields, step, validator mode, destination selection, and a
 * managed app-private temp file for a custom cover across configuration changes without
 * stuffing raw image bytes into a Bundle.
 */
class EditedEpubDraftViewModel : ViewModel() {

    private val _state = MutableStateFlow(EditedEpubDraftState())
    val state: StateFlow<EditedEpubDraftState> = _state.asStateFlow()

    /** Paths handed to an in-flight export so [onCleared] does not delete them early. */
    private val protectedTempPaths = mutableSetOf<String>()
    private var draftCacheDir: File? = null
    private var appliedDefaultsBookKey: Pair<Long, String>? = null

    fun ensureInitialized(
        bookId: Long,
        fileKey: String,
        bookTitle: String,
        bookAuthor: String,
        bookLanguage: String,
        cacheDir: File
    ) {
        draftCacheDir = File(cacheDir, COVER_CACHE_SUBDIR)
        pruneStaleDraftCovers(draftCacheDir)
        val cur = _state.value
        if (cur.initializedForBookId == bookId && cur.initializedForFileKey == fileKey) {
            return
        }
        appliedDefaultsBookKey = null
        cur.customCoverTempPath?.let { deleteTempIfUnprotected(it) }
        _state.value = EditedEpubDraftState(
            initializedForBookId = bookId,
            initializedForFileKey = fileKey,
            title = bookTitle,
            author = bookAuthor,
            language = bookLanguage
        )
    }

    /**
     * Applies edition-validated remembered defaults once per newly opened book draft.
     * Never carries over per-book metadata, custom cover files, step, or destinations.
     */
    fun applyRememberedDefaultsIfFresh(
        bookId: Long,
        fileKey: String,
        defaults: ResolvedEpubExportDefaults
    ) {
        val key = bookId to fileKey
        if (appliedDefaultsBookKey == key) return
        val cur = _state.value
        if (cur.initializedForBookId != bookId || cur.initializedForFileKey != fileKey) return
        appliedDefaultsBookKey = key
        _state.update {
            it.copy(
                applyRules = defaults.applyRules,
                checkMode = EditedEpubCheckMode.normalize(defaults.checkMode),
                showMoreDetails = defaults.showMoreDetails
            )
        }
    }

    fun resetReusableOptionsToDefaults() {
        _state.update {
            it.copy(
                applyRules = true,
                checkMode = EditedEpubCheckMode.BUILTIN,
                showMoreDetails = false
            )
        }
    }

    fun setStep(step: Int) {
        _state.update { it.copy(step = step.coerceIn(1, 5)) }
    }

    fun setApplyRules(apply: Boolean) {
        _state.update { it.copy(applyRules = apply) }
    }

    fun updateTitle(v: String) = _state.update { it.copy(title = v) }
    fun updateSubtitle(v: String) = _state.update { it.copy(subtitle = v) }
    fun updateAuthor(v: String) = _state.update { it.copy(author = v) }
    fun updateLanguage(v: String) = _state.update { it.copy(language = v) }
    fun updateSeries(v: String) = _state.update { it.copy(series = v) }
    fun updateSeriesIndex(v: String) = _state.update { it.copy(seriesIndex = v) }
    fun updatePublisher(v: String) = _state.update { it.copy(publisher = v) }
    fun updateDate(v: String) = _state.update { it.copy(date = v) }
    fun updateIdentifier(v: String) = _state.update { it.copy(identifier = v) }
    fun updateRights(v: String) = _state.update { it.copy(rights = v) }
    fun updateSynopsis(v: String) = _state.update { it.copy(synopsis = v) }
    fun updateSubjectDraft(v: String) = _state.update { it.copy(subjectDraft = v) }

    fun toggleMoreDetails() {
        _state.update { it.copy(showMoreDetails = !it.showMoreDetails) }
    }

    fun addSubject() {
        _state.update { cur ->
            val trimmed = cur.subjectDraft.trim()
            if (trimmed.isEmpty() || trimmed in cur.subjects) {
                cur.copy(subjectDraft = "")
            } else {
                cur.copy(subjects = cur.subjects + trimmed, subjectDraft = "")
            }
        }
    }

    fun removeSubject(subject: String) {
        _state.update { it.copy(subjects = it.subjects - subject) }
    }

    fun setCheckMode(mode: String) {
        _state.update { it.copy(checkMode = EditedEpubCheckMode.normalize(mode)) }
    }

    fun setDestination(uriString: String?, displayName: String, error: String? = null) {
        _state.update {
            it.copy(
                destinationUriString = uriString,
                destinationName = displayName,
                destinationError = error
            )
        }
    }

    fun setDestinationError(error: String?) {
        _state.update { it.copy(destinationError = error) }
    }

    /**
     * Resets only uncommitted draft fields back to Step 1 without cancelling or deleting any
     * running or completed export in EditedBookExportCoordinator.
     */
    fun resetDraftForTourStartOver(
        bookTitle: String,
        bookAuthor: String,
        bookLanguage: String
    ) {
        val cur = _state.value
        cur.customCoverTempPath?.let { deleteTempIfUnprotected(it) }
        _state.value = EditedEpubDraftState(
            initializedForBookId = cur.initializedForBookId,
            initializedForFileKey = cur.initializedForFileKey,
            step = 1,
            applyRules = true,
            title = bookTitle,
            author = bookAuthor,
            language = bookLanguage
        )
    }

    fun clearCustomCover() {
        val oldPath = _state.value.customCoverTempPath
        if (oldPath != null) deleteTempIfUnprotected(oldPath)
        _state.update {
            it.copy(
                coverMode = EditedEpubCoverMode.ORIGINAL,
                customCoverTempPath = null,
                customCoverMime = null,
                customCoverName = null,
                customCoverError = null,
                isCopyingCover = false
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
                    val target = File(dir, "edited_cover_${UUID.randomUUID()}.img")
                    val input = appContext.contentResolver.openInputStream(uri)
                        ?: throw IllegalStateException("Could not open the selected image.")
                    input.use { stream ->
                        target.outputStream().use { out -> stream.copyTo(out, 32 * 1024) }
                    }
                    if (target.length() == 0L) {
                        runCatching { target.delete() }
                        throw IllegalStateException("The selected image file is empty.")
                    }
                    val mime = appContext.contentResolver.getType(uri)
                    Triple(target.absolutePath, mime, displayName?.takeIf { it.isNotBlank() } ?: "cover-image")
                }
            }
            result.onSuccess { (path, mime, name) ->
                if (previousPath != null && previousPath != path) {
                    deleteTempIfUnprotected(previousPath)
                }
                _state.update {
                    it.copy(
                        coverMode = EditedEpubCoverMode.CUSTOM,
                        customCoverTempPath = path,
                        customCoverMime = mime,
                        customCoverName = name,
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

    fun startOfficialDownload(context: Context, onComplete: (Boolean) -> Unit) {
        if (_state.value.epubCheckDownloading) return
        val appContext = context.applicationContext
        _state.update {
            it.copy(
                epubCheckDownloading = true,
                downloadProgress = 0f,
                downloadFailed = false,
                downloadErrorMessage = null
            )
        }
        viewModelScope.launch {
            val ok = EpubCheckRunner.download(appContext) { p ->
                _state.update { it.copy(downloadProgress = p.coerceIn(0f, 1f)) }
            }
            _state.update {
                it.copy(
                    epubCheckDownloading = false,
                    downloadFailed = !ok,
                    downloadErrorMessage = if (ok) null else EpubCheckRunner.lastDownloadError
                )
            }
            onComplete(ok)
        }
    }

    /**
     * Reads the custom cover snapshot (if selected) and builds the exact
     * [EpubMetadataOverride] preserving blank-keeps-original OPF semantics.
     */
    suspend fun buildMetadataOverride(
        bookTitle: String,
        bookAuthor: String,
        bookLanguage: String
    ): Result<EpubMetadataOverride> {
        val cur = _state.value
        var coverBytes: ByteArray? = null
        var coverMime: String? = null
        var coverName: String? = null

        if (cur.coverMode == EditedEpubCoverMode.CUSTOM) {
            val path = cur.customCoverTempPath
            if (path.isNullOrBlank()) {
                return Result.failure(IllegalStateException("Selected cover image is missing. Choose another image or keep the original cover."))
            }
            val readResult = withContext(Dispatchers.IO) {
                runCatching {
                    val file = File(path)
                    if (!file.isFile || file.length() == 0L) {
                        throw IllegalStateException("Selected cover image can no longer be read. Choose another image or keep the original cover.")
                    }
                    file.readBytes()
                }
            }
            coverBytes = readResult.getOrElse { return Result.failure(it) }
            coverMime = cur.customCoverMime
            coverName = cur.customCoverName ?: "cover-image"
        }

        return Result.success(
            EpubMetadataOverride(
                title = cur.title.trim().takeIf { it.isNotEmpty() && it != bookTitle },
                subtitle = cur.subtitle.trim().ifEmpty { null },
                author = cur.author.trim().takeIf { it.isNotEmpty() && it != bookAuthor },
                publisher = cur.publisher.trim().ifEmpty { null },
                language = cur.language.trim().takeIf { it.isNotEmpty() && it != bookLanguage },
                date = cur.date.trim().ifEmpty { null },
                identifier = cur.identifier.trim().ifEmpty { null },
                rights = cur.rights.trim().ifEmpty { null },
                series = cur.series.trim().ifEmpty { null },
                seriesIndex = cur.seriesIndex.trim().ifEmpty { null },
                subjects = cur.subjects.map { it.trim() }.filter { it.isNotEmpty() }.distinct(),
                synopsis = cur.synopsis.trim().ifEmpty { null },
                coverBytes = coverBytes,
                coverFileName = coverName,
                coverMimeType = coverMime
            )
        )
    }

    fun markTempPathSubmitted(path: String?) {
        if (!path.isNullOrBlank()) {
            synchronized(protectedTempPaths) { protectedTempPaths.add(path) }
        }
    }

    fun releaseTempPath(path: String?) {
        if (!path.isNullOrBlank()) {
            synchronized(protectedTempPaths) { protectedTempPaths.remove(path) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        _state.value.customCoverTempPath?.let { deleteTempIfUnprotected(it) }
    }

    private fun deleteTempIfUnprotected(path: String) {
        val protected = synchronized(protectedTempPaths) { path in protectedTempPaths }
        if (!protected) {
            runCatching { File(path).delete() }
        }
    }

    companion object {
        private const val COVER_CACHE_SUBDIR = "edited_epub_cover_drafts"
        private const val STALE_AGE_MS = 24L * 60L * 60L * 1000L

        private fun pruneStaleDraftCovers(dir: File?) {
            if (dir == null || !dir.isDirectory) return
            val cutoff = System.currentTimeMillis() - STALE_AGE_MS
            dir.listFiles()?.forEach { file ->
                if (file.isFile && file.lastModified() < cutoff) {
                    runCatching { file.delete() }
                }
            }
        }
    }
}
