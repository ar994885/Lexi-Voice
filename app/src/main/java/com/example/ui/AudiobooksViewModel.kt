package com.example.ui

import android.app.Application
import android.content.Intent
import android.net.Uri
import android.os.Environment
import androidx.documentfile.provider.DocumentFile
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import java.io.File
import com.example.LexiVoiceApplication
import com.example.data.db.AudiobookEntity
import com.example.data.db.FolderScopeEntity
import com.example.data.repo.AudiobookRepository
import com.example.data.repo.AudioExclusionPreview
import com.example.data.repo.AudioExclusionResult
import com.example.data.repo.ExclusionExistingRowsAction
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class AudiobooksViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as LexiVoiceApplication
    private val repo = app.audiobookRepository

    val audiobooks: StateFlow<List<AudiobookEntity>> = repo.audiobooks
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Independent B5 audio watch folders (`AUDIO_WATCH`). */
    val audioWatchFolders: StateFlow<List<FolderScopeEntity>> = repo.audioWatchFolders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** Reusable B4 excluded audio folders state for B5 (Listen → ⋮ → Audio folders). */
    val excludedAudioFolders: StateFlow<List<FolderScopeEntity>> = repo.excludedAudioFolders
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _isScanning = MutableStateFlow(false)
    val isScanning: StateFlow<Boolean> = _isScanning.asStateFlow()

    fun scanFoldersForM4b() {
        if (_isScanning.value) return
        viewModelScope.launch {
            _isScanning.value = true
            runCatching { repo.scanFoldersForM4b() }
            _isScanning.value = false
        }
    }

    fun addAudioWatchFolder(
        uriOrPath: String,
        displayName: String,
        isDirectPath: Boolean,
        scanAfter: Boolean = true,
        onComplete: ((FolderScopeEntity?) -> Unit)? = null
    ) {
        viewModelScope.launch {
            _isScanning.value = scanAfter
            val scope = runCatching {
                repo.addAudioWatchFolder(
                    rawUriOrPath = uriOrPath,
                    displayName = displayName,
                    isDirectPath = isDirectPath,
                    scanAfter = scanAfter
                )
            }.getOrNull()
            _isScanning.value = false
            onComplete?.invoke(scope)
        }
    }

    fun addAudioWatchFolderUri(
        treeUri: Uri,
        onComplete: ((FolderScopeEntity?) -> Unit)? = null
    ) {
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val displayName = runCatching {
            DocumentFile.fromTreeUri(app, treeUri)?.name
        }.getOrNull().orEmpty().ifBlank {
            treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/').orEmpty()
                .ifBlank { "Audio Folder" }
        }
        addAudioWatchFolder(
            uriOrPath = treeUri.toString(),
            displayName = displayName,
            isDirectPath = false,
            scanAfter = true,
            onComplete = onComplete
        )
    }

    fun removeAudioWatchFolder(rawUriOrPath: String) {
        viewModelScope.launch {
            repo.removeAudioWatchFolder(rawUriOrPath)
        }
    }

    fun removeAllAudioWatchFolders() {
        viewModelScope.launch { repo.removeAllAudioWatchFolders() }
    }

    fun refreshAudioWatchFolder(scope: FolderScopeEntity) {
        viewModelScope.launch {
            _isScanning.value = true
            runCatching { repo.refreshAudioWatchFolder(scope) }
            _isScanning.value = false
        }
    }

    fun commonStorageDirectories(): List<File> {
        val ext = Environment.getExternalStorageDirectory()
        return listOf(
            File(ext, "Audiobooks"),
            File(ext, "Books"),
            File(ext, "Download"),
            File(ext, "Documents"),
            ext
        ).distinctBy { it.absolutePath }
    }

    suspend fun previewAudioExclusion(rawUriOrPath: String): AudioExclusionPreview =
        repo.previewAudioExclusion(rawUriOrPath)

    fun excludeAudioFolder(
        uriOrPath: String,
        displayName: String,
        isDirectPath: Boolean,
        existingRowsAction: ExclusionExistingRowsAction = ExclusionExistingRowsAction.KEEP_VISIBLE,
        onResult: ((AudioExclusionResult) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val result = repo.addAudioExclusion(
                rawUriOrPath = uriOrPath,
                displayName = displayName,
                isDirectPath = isDirectPath,
                existingRowsAction = existingRowsAction
            )
            onResult?.invoke(result)
        }
    }

    fun excludeAudioFolderUri(
        treeUri: Uri,
        existingRowsAction: ExclusionExistingRowsAction = ExclusionExistingRowsAction.KEEP_VISIBLE,
        onResult: ((AudioExclusionResult) -> Unit)? = null
    ) {
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        val displayName = runCatching {
            DocumentFile.fromTreeUri(app, treeUri)?.name
        }.getOrNull().orEmpty().ifBlank {
            treeUri.lastPathSegment?.substringAfterLast(':')?.substringAfterLast('/').orEmpty()
                .ifBlank { "Excluded Folder" }
        }
        excludeAudioFolder(
            uriOrPath = treeUri.toString(),
            displayName = displayName,
            isDirectPath = false,
            existingRowsAction = existingRowsAction,
            onResult = onResult
        )
    }

    fun removeAudioExclusion(
        rawUriOrPath: String,
        rescanAfter: Boolean = false,
        onComplete: ((Int) -> Unit)? = null
    ) {
        viewModelScope.launch {
            val restored = repo.removeAudioExclusion(rawUriOrPath)
            if (rescanAfter) {
                _isScanning.value = true
                runCatching { repo.scanFoldersForM4b() }
                _isScanning.value = false
            }
            onComplete?.invoke(restored)
        }
    }

    fun importM4bUri(uri: Uri, onImported: (Long) -> Unit) {
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                uri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        viewModelScope.launch {
            val entity = repo.importM4bUri(uri)
            if (entity != null && entity.id > 0L) {
                onImported(entity.id)
            }
        }
    }

    fun deleteAudiobook(id: Long) {
        viewModelScope.launch {
            repo.deleteAudiobook(id)
        }
    }

    /**
     * What "import a folder that already has a sync_map.json" is doing, so Listen can show the
     * outcome — a list of the files it could not find, or a question it cannot answer alone.
     */
    sealed interface FolderImportState {
        object Busy : FolderImportState

        data class Message(val text: String) : FolderImportState

        data class ChooseBook(
            val pending: PendingFolderImport,
            val candidates: List<AudiobookRepository.EpubCandidate>
        ) : FolderImportState

        data class Imported(val audiobookId: Long, val text: String) : FolderImportState
    }

    /** The folder the user picked, kept while they answer "which book is this?". */
    data class PendingFolderImport(
        val folderUri: String,
        val isDirectPath: Boolean,
        val mapText: String,
        val mapLocation: String
    )

    private val _folderImport = MutableStateFlow<FolderImportState?>(null)
    val folderImport: StateFlow<FolderImportState?> = _folderImport.asStateFlow()

    /**
     * Imports a folder holding a `sync_map.json` plus the audio it names, as one linked
     * audiobook. Reading the map is the caller's folder pick; everything after it is the
     * repository's, including refusing a folder whose audio has moved.
     */
    fun importFolderWithSyncMap(treeUri: Uri) {
        runCatching {
            app.contentResolver.takePersistableUriPermission(
                treeUri,
                Intent.FLAG_GRANT_READ_URI_PERMISSION
            )
        }
        _folderImport.value = FolderImportState.Busy
        viewModelScope.launch {
            val mapDoc = withContext(Dispatchers.IO) {
                val tree = runCatching { DocumentFile.fromTreeUri(app, treeUri) }.getOrNull()
                runCatching { tree?.findFile("sync_map.json")?.takeIf { it.isFile } }.getOrNull()
            }
            if (mapDoc == null) {
                _folderImport.value = FolderImportState.Message(
                    "That folder has no sync_map.json. Pick the folder the map sits in."
                )
                return@launch
            }
            val text = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openInputStream(mapDoc.uri)
                        ?.bufferedReader()
                        ?.use { it.readText() }
                }.getOrNull()
            }
            if (text.isNullOrBlank()) {
                _folderImport.value = FolderImportState.Message(
                    "sync_map.json could not be read. The folder permission may have expired — pick it again."
                )
                return@launch
            }
            val pending = PendingFolderImport(
                folderUri = treeUri.toString(),
                isDirectPath = false,
                mapText = text,
                mapLocation = mapDoc.uri.toString()
            )
            runFolderImport(pending, null, false)
        }
    }

    /** The user answered "which book is this?" — null means "link none of these". */
    fun chooseEpubForFolderImport(candidate: AudiobookRepository.EpubCandidate?) {
        val state = _folderImport.value as? FolderImportState.ChooseBook ?: return
        _folderImport.value = FolderImportState.Busy
        viewModelScope.launch {
            runFolderImport(
                pending = state.pending,
                // "" is a real answer: link the audio to no book and leave it playable.
                epubKey = candidate?.fileKey ?: "",
                epubIsDirect = candidate?.isDirectPath ?: false
            )
        }
    }

    fun dismissFolderImport() {
        _folderImport.value = null
    }

    private suspend fun runFolderImport(
        pending: PendingFolderImport,
        epubKey: String?,
        epubIsDirect: Boolean
    ) {
        val outcome = runCatching {
            repo.importFolderWithSyncMap(
                folderUri = pending.folderUri,
                isDirectPath = pending.isDirectPath,
                mapText = pending.mapText,
                mapLocation = pending.mapLocation,
                chosenEpubKey = epubKey,
                chosenEpubIsDirect = epubIsDirect
            )
        }
        val failure = outcome.exceptionOrNull()
        if (failure != null) {
            _folderImport.value = FolderImportState.Message(
                "Import failed: ${failure.message ?: failure.javaClass.simpleName}"
            )
            return
        }
        _folderImport.value = when (val result = outcome.getOrThrow()) {
            is AudiobookRepository.FolderImportResult.Imported -> FolderImportState.Imported(
                audiobookId = result.audiobookId,
                text = buildString {
                    append("Linked ${result.chapterCount} chapters across ${result.chapterFileCount} audio file")
                    append(if (result.chapterFileCount == 1) "." else "s.")
                    if (result.repairedPaths > 0) {
                        append(" ${result.repairedPaths} paths were re-found by file name.")
                    }
                    if (result.leftoverRows > 0) {
                        // Left in place on purpose: an unlinked entry at 0:00 is not proof the
                        // scan made it, so removing one could delete a book the user added.
                        append(
                            " ${result.leftoverRows} older single-file entr" +
                                (if (result.leftoverRows == 1) "y is" else "ies are") +
                                " still in Listen for the same audio — remove " +
                                (if (result.leftoverRows == 1) "it" else "them") +
                                " there if you do not want it."
                        )
                    }
                }
            )

            is AudiobookRepository.FolderImportResult.MissingAudio -> FolderImportState.Message(
                missingAudioMessage(result.missing)
            )

            is AudiobookRepository.FolderImportResult.AmbiguousAudio -> FolderImportState.Message(
                ambiguousAudioMessage(result.names)
            )

            is AudiobookRepository.FolderImportResult.Unreadable ->
                FolderImportState.Message(result.reason)

            // Always a choice, even with no books to choose from: "Import without a book" is
            // the answer for a library that has no EPUBs yet, and blocking the import there
            // made the folder impossible to add until something unrelated was imported first.
            is AudiobookRepository.FolderImportResult.NeedsEpubChoice ->
                FolderImportState.ChooseBook(pending, result.candidates)
        }
    }

    /**
     * Says which names are ambiguous, and why nothing was bound: picking the first match would
     * play a different volume of the same book.
     */
    private fun ambiguousAudioMessage(names: List<String>): String {
        val shown = names.take(5).joinToString("\n") { "• $it" }
        val more = if (names.size > 5) "\n…and ${names.size - 5} more" else ""
        return "Nothing was imported: ${names.size} name(s) in the map match more than one file " +
            "in that folder.\n\n$shown$more\n\nGive each volume's files distinct names, or " +
            "import the folder that holds one of them."
    }

    /** Says which files are missing, not just how many: the paths are what the user can fix. */
    private fun missingAudioMessage(missing: List<String>): String {
        val shown = missing.take(5).joinToString("\n") { "• ${it.substringAfterLast('/')}" }
        val more = if (missing.size > 5) "\n…and ${missing.size - 5} more" else ""
        return "Nothing was imported: ${missing.size} audio file(s) are not where the map says." +
            "\n\n$shown$more\n\nMove the audio back, or import the folder that holds it."
    }
}
