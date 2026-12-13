package com.example.ui

import android.app.Application
import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.LexiVoiceApplication
import com.example.audiobook.M4bPlaybackService
import com.example.audiobook.SyncAlignmentSerializer
import com.example.data.db.AudiobookEntity
import com.example.attribution.CastCandidate
import com.example.attribution.CastNarrativeConfig
import com.example.attribution.Gender
import com.example.data.db.BookCharacterEntity
import com.example.data.db.BookEntity
import com.example.data.db.BookmarkEntity
import com.example.data.prefs.ReaderFontFamily
import com.example.data.repo.ChapterCastResult
import com.example.data.repo.WholeBookCastService
import com.example.data.repo.WholeBookCastStateHolder
import com.example.data.prefs.ReaderSettings
import com.example.epub.EpubChapterSummary
import com.example.epub.EpubParser
import com.example.epub.allHrefs
import com.example.epub.continuationAnchorId
import com.example.epub.continuationHrefs
import com.example.export.EpubExportResult
import com.example.export.EpubExporter
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.TtsPlaybackService
import com.example.tts.TtsSessionContent
import com.example.tts.TtsSourceType
import com.example.tts.TtsStateHolder
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets

data class ReaderUiState(
    val isLoading: Boolean = true,
    val book: BookEntity? = null,
    val chapters: List<EpubChapterSummary> = emptyList(),
    val currentChapterIndex: Int = 0,
    val webChapterPayload: EpubParser.WebChapterPayload? = null,
    val jumpHighlightSentenceIndex: Int = -1,
    val initialPageOnLoad: Int = 0,
    val initialAnchorOnLoad: String? = null,
    val errorMessage: String? = null
)

class ReaderViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as LexiVoiceApplication
    private val libraryRepo = app.libraryRepository
    private val prefsRepo = app.preferencesRepository
    private val bookmarkDao = app.database.bookmarkDao()
    private val bookDao = app.database.bookDao()

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    val readerSettings: StateFlow<ReaderSettings> = prefsRepo.readerSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReaderSettings())

    private val _importedCustomFonts = MutableStateFlow<List<String>>(emptyList())
    val importedCustomFonts: StateFlow<List<String>> = _importedCustomFonts.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _searchResults = MutableStateFlow<List<EpubParser.InBookSearchResult>>(emptyList())
    val searchResults: StateFlow<List<EpubParser.InBookSearchResult>> = _searchResults.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    val bookmarksAndHighlights: Flow<List<BookmarkEntity>> = _uiState
        .flatMapLatest { state ->
            val id = state.book?.id ?: return@flatMapLatest flowOf(emptyList())
            bookmarkDao.observeBookmarksForBook(id)
        }

    private var pendingJumpBookId: Long = -1L
    private var pendingJumpChapter: Int = -1
    private var pendingJumpSentence: Int = -1

    init {
        refreshCustomFonts(application)
    }

    fun refreshCustomFonts(context: Context = app) {
        val dir = File(context.filesDir, "custom_fonts")
        val names = dir.listFiles()
            ?.filter { it.isFile && (it.extension.equals("ttf", true) || it.extension.equals("otf", true)) }
            ?.map { it.nameWithoutExtension }
            ?.sorted()
            .orEmpty()
        _importedCustomFonts.value = names
    }

    fun selectCustomFont(fontNameWithoutExt: String) {
        updateReaderSettings {
            it.copy(
                fontFamily = ReaderFontFamily.CUSTOM,
                customFontName = fontNameWithoutExt
            )
        }
    }

    fun deleteCustomFont(fontNameWithoutExt: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val dir = File(app.filesDir, "custom_fonts")
            dir.listFiles()?.filter { it.nameWithoutExtension == fontNameWithoutExt }?.forEach { it.delete() }
            refreshCustomFonts(app)
            val current = readerSettings.value
            if (current.fontFamily == ReaderFontFamily.CUSTOM && current.customFontName == fontNameWithoutExt) {
                prefsRepo.updateReaderSettings {
                    it.copy(fontFamily = ReaderFontFamily.ORIGINAL, customFontName = "")
                }
            }
        }
    }

    fun updateSearchQuery(query: String) {
        _searchQuery.value = query
        if (query.trim().length < 2) {
            _searchResults.value = emptyList()
        }
    }

    fun executeInBookSearch() {
        val current = _uiState.value
        val book = current.book ?: return
        val q = _searchQuery.value.trim()
        if (q.length < 2 || current.chapters.isEmpty()) {
            _searchResults.value = emptyList()
            return
        }
        viewModelScope.launch {
            _isSearching.value = true
            val hits = withContext(Dispatchers.IO) {
                EpubParser.searchBookChapters(
                    context = app,
                    fileKey = book.fileKey,
                    isDirectPath = book.isDirectPath,
                    chapters = current.chapters,
                    query = q
                )
            }
            _searchResults.value = hits
            _isSearching.value = false
        }
    }

    fun toggleBookmarkAtCurrentPosition(sentenceIndex: Int) {
        val current = _uiState.value
        val book = current.book ?: return
        val chIdx = current.currentChapterIndex
        val safeSent = sentenceIndex.coerceAtLeast(0)
        val chTitle = current.chapters.getOrNull(chIdx)?.title ?: "Chapter ${chIdx + 1}"
        val previewSnippet = current.webChapterPayload?.sentences?.getOrNull(safeSent)?.text?.take(90)
            ?: chTitle

        viewModelScope.launch {
            if (bookmarkDao.hasBookmarkForChapter(book.id, chIdx)) {
                bookmarkDao.deleteBookmarkForChapter(book.id, chIdx)
            } else {
                bookmarkDao.insertBookmark(
                    BookmarkEntity(
                        bookId = book.id,
                        chapterIndex = chIdx,
                        sentenceIndex = safeSent,
                        selectedText = previewSnippet,
                        note = chTitle,
                        colorHex = "#90CAF9",
                        type = "BOOKMARK"
                    )
                )
            }
            app.backupSyncRepository.scheduleAutoMirror()
        }
    }

    // The chapters either side of the one on screen, parsed ahead of time so a page turned
    // past the end of a chapter lands on the neighbour's real first page instead of a blank
    // sheet. Only Paged mode reads these; Continuous Flow never asks.
    private val _prevChapterNeighbor = MutableStateFlow<EpubParser.WebChapterPayload?>(null)
    val prevChapterNeighbor: StateFlow<EpubParser.WebChapterPayload?> = _prevChapterNeighbor
    private val _nextChapterNeighbor = MutableStateFlow<EpubParser.WebChapterPayload?>(null)
    val nextChapterNeighbor: StateFlow<EpubParser.WebChapterPayload?> = _nextChapterNeighbor
    private var neighborPreloadJob: Job? = null
    private var scrollSaveJob: Job? = null

    /** The cast for the open book, newest first, for the Character Voices sheet. */
    val bookCharacters: StateFlow<List<BookCharacterEntity>> = _uiState
        .map { it.book?.id ?: -1L }
        .distinctUntilChanged()
        .flatMapLatest { id ->
            if (id > 0L) app.characterVoiceRepository.observeCharactersForBook(id)
            else flowOf(emptyList())
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    /** Narrator gender and first-person protagonist, for the cast sheet's setup section. */
    private val _narrativeConfig = MutableStateFlow(CastNarrativeConfig())
    val narrativeConfig: StateFlow<CastNarrativeConfig> = _narrativeConfig

    private val _isAnalyzingCast = MutableStateFlow(false)
    val isAnalyzingCast: StateFlow<Boolean> = _isAnalyzingCast

    private val _castingError = MutableStateFlow<String?>(null)
    val castingError: StateFlow<String?> = _castingError

    /**
     * Names the last analysis found but did not promote: they never speak, so they are
     * offered for review with the line that triggered them rather than added to the cast.
     */
    private val _castCandidates = MutableStateFlow<List<CastCandidate>>(emptyList())
    val castCandidates: StateFlow<List<CastCandidate>> = _castCandidates

    private val _editedTerms = MutableStateFlow<List<com.example.data.db.PronunciationRuleEntity>>(emptyList())
    val editedTerms: StateFlow<List<com.example.data.db.PronunciationRuleEntity>> = _editedTerms

    private var termsJob: Job? = null

    private fun observeEditedTerms(bookId: Long) {
        termsJob?.cancel()
        termsJob = viewModelScope.launch {
            app.pronunciationRepository.observeTermRulesForBook(bookId).collect { list ->
                _editedTerms.value = list
            }
        }
    }

    /**
     * A term edit is stored as a book-scoped rule that changes the page and the
     * export, and never the spoken voice.
     */
    fun saveEditedTerm(
        id: Long,
        original: String,
        replacement: String,
        termScope: String,
        matchCase: Boolean = false,
        sentenceIndex: Int,
        startOffset: Int,
        endOffset: Int,
        chapterKey: String = "",
        occurrenceIndex: Int = 0
    ) {
        val book = _uiState.value.book ?: return
        viewModelScope.launch {
            // The selection was made on text that already has whole-book terms
            // applied. Store the underlying text instead, so this anchor still
            // resolves if the whole-book rule is created later.
            val bookTerms = runCatching {
                app.pronunciationRepository.getRulesForExport(book.id)
            }.getOrDefault(emptyList())
            val underlying = bookTerms.firstOrNull {
                it.kind == "TERM" && it.termScope == "BOOK" && it.isEnabled &&
                    it.replaceWith.equals(original.trim(), ignoreCase = true)
            }?.findText ?: original
            app.pronunciationRepository.saveRule(
                id = id,
                findText = underlying,
                replaceWith = replacement,
                scope = com.example.data.db.PronunciationScope.BOOK,
                bookId = book.id,
                matchCase = matchCase,
                wholeWordOnly = true,
                isEnabled = true,
                applyToAudio = false,
                applyToReaderText = true,
                kind = "TERM",
                termScope = termScope,
                sentenceIndex = sentenceIndex,
                startOffset = startOffset,
                endOffset = endOffset,
                chapterKey = chapterKey,
                occurrenceIndex = occurrenceIndex
            )
            app.backupSyncRepository.scheduleAutoMirror()
        }
    }

    fun deleteEditedTerm(id: Long) {
        viewModelScope.launch {
            app.pronunciationRepository.deleteRule(id)
            app.backupSyncRepository.scheduleAutoMirror()
        }
    }

    fun saveHighlight(
        sentenceIndex: Int,
        selectedText: String,
        colorHex: String,
        startOffset: Int = -1,
        endOffset: Int = -1,
        highlightAll: Boolean = false,
        note: String = "",
        noteImage: String = ""
    ) {
        val current = _uiState.value
        val book = current.book ?: return
        val chIdx = current.currentChapterIndex
        viewModelScope.launch {
            bookmarkDao.insertBookmark(
                BookmarkEntity(
                    bookId = book.id,
                    chapterIndex = chIdx,
                    sentenceIndex = sentenceIndex.coerceAtLeast(0),
                    selectedText = selectedText.trim(),
                    // The note used to hold the chapter title, which meant every
                    // highlight opened with a note it never had.
                    note = note.trim(),
                    noteImage = noteImage,
                    colorHex = colorHex,
                    type = "HIGHLIGHT",
                    startOffset = startOffset.coerceAtLeast(0),
                    endOffset = endOffset.coerceAtLeast(0),
                    highlightAll = highlightAll
                )
            )
            app.backupSyncRepository.scheduleAutoMirror()
        }
    }

    fun updateHighlightNote(id: Long, note: String, noteImage: String, highlightAll: Boolean) {
        viewModelScope.launch {
            bookmarkDao.updateBookmarkNote(
                id = id,
                note = note.trim(),
                noteImage = noteImage,
                highlightAll = highlightAll
            )
            app.backupSyncRepository.scheduleAutoMirror()
        }
    }

    fun deleteBookmarkOrHighlight(id: Long) {
        viewModelScope.launch {
            bookmarkDao.deleteBookmark(id)
            app.backupSyncRepository.scheduleAutoMirror()
        }
    }

    fun markCurrentBookFinished(finished: Boolean = true) {
        val book = _uiState.value.book ?: return
        viewModelScope.launch {
            bookDao.updateBookFinished(book.id, finished)
            _uiState.value = _uiState.value.copy(book = book.copy(isFinished = finished))
        }
    }

    fun requestJumpToLocation(bookId: Long, chapterIndex: Int, sentenceIndex: Int) {
        val current = _uiState.value
        if (current.book?.id == bookId && !current.isLoading && current.chapters.isNotEmpty()) {
            val targetCh = chapterIndex.coerceIn(0, current.chapters.lastIndex)
            val safeSent = sentenceIndex.coerceAtLeast(0)
            if (targetCh == current.currentChapterIndex) {
                _uiState.value = current.copy(jumpHighlightSentenceIndex = safeSent)
            } else {
                viewModelScope.launch {
                    val summary = current.chapters[targetCh]
                    val payload = withContext(Dispatchers.IO) {
                        val visualRules = app.pronunciationRepository.getEnabledRulesForReaderDisplay(current.book.id)
                        EpubParser.loadChapterForWebView(
                            context = app,
                            fileKey = current.book.fileKey,
                            isDirectPath = current.book.isDirectPath,
                            chapterIndex = targetCh,
                            chapterHref = summary.href,
                            chapterTitle = summary.title,
                            visualRules = visualRules,
                            bookId = current.book.id,
                            continuationHrefs = summary.continuationHrefs
                        )
                    }
                    _uiState.value = _uiState.value.copy(
                        currentChapterIndex = targetCh,
                        webChapterPayload = payload,
                        jumpHighlightSentenceIndex = safeSent
                    )
                    if (!TtsStateHolder.state.value.isPlaying || TtsStateHolder.state.value.bookId == current.book.id) {
                        pushSessionToTts(current.book, current.chapters, targetCh, payload)
                    }
                }
            }
        } else {
            pendingJumpBookId = bookId
            pendingJumpChapter = chapterIndex
            pendingJumpSentence = sentenceIndex
        }
    }

    fun openBook(bookId: Long) {
        observeEditedTerms(bookId)
        viewModelScope.launch {
            // Re-entering the reader runs this again (ReaderScreen's LaunchedEffect(bookId)),
            // and wiping the state here nulls webChapterPayload — which drops the WebView out
            // of the composition, rebuilds it and re-parses the chapter. That is the three
            // "chapter load" lines the Phase 14B log showed per entry (Phase 15.4). Keep the
            // chapter that is already on screen while the re-open runs; the payload that
            // comes back is byte-identical, so the WebView sees the same content key and
            // does not reload.
            val previous = _uiState.value
            _uiState.value = if (previous.book?.id == bookId && previous.webChapterPayload != null) {
                previous.copy(isLoading = true)
            } else {
                ReaderUiState(isLoading = true)
            }
            val book = libraryRepo.getBookById(bookId)
            if (book == null) {
                _uiState.value = ReaderUiState(isLoading = false, errorMessage = "Book not found")
                return@launch
            }

            val structure = withContext(Dispatchers.IO) {
                EpubParser.parseBookStructure(
                    context = app,
                    fileKey = book.fileKey,
                    isDirectPath = book.isDirectPath,
                    fallbackTitle = book.title
                )
            }

            val chapters = structure.chapters
            if (chapters.isEmpty()) {
                _uiState.value = ReaderUiState(
                    isLoading = false,
                    book = book,
                    errorMessage = "Could not parse chapters in this EPUB file."
                )
                return@launch
            }

            val hasPendingJump = pendingJumpBookId == bookId && pendingJumpChapter >= 0
            // Indexing only reads the package document, where a chapter split over four files
            // counts as four. Now that the real list is known, store the real count so the
            // shelf and the book screen stop saying "Ch 5 / 692" for a 407-chapter book.
            if (book.chapterCount != chapters.size) {
                libraryRepo.updateChapterCount(book.id, chapters.size)
            }
            val targetChapterIdx = if (hasPendingJump) {
                pendingJumpChapter.coerceIn(0, chapters.lastIndex)
            } else {
                book.currentChapterIndex.coerceIn(0, chapters.lastIndex)
                }
                // A sentence index is chapter-relative, so it may only be applied to the
                // chapter it was saved in. Without this guard a position from chapter 700
                // was replayed at the same sentence number of whatever chapter opened —
                // "it opens at the same spot in any chapter".
                val jumpSentence = if (hasPendingJump) {
                    pendingJumpSentence.coerceAtLeast(0)
                } else if (book.currentSentenceIndex > 0 &&
                    book.currentChapterIndex == targetChapterIdx
                ) {
                    book.currentSentenceIndex
                } else {
                    -1
                }
if (hasPendingJump) {
pendingJumpBookId = -1L
pendingJumpChapter = -1
pendingJumpSentence = -1
}
val payload = withContext(Dispatchers.IO) {
val visualRules = app.pronunciationRepository.getEnabledRulesForReaderDisplay(book.id)
EpubParser.loadChapterForWebView(
context = app,
fileKey = book.fileKey,
isDirectPath = book.isDirectPath,
chapterIndex = targetChapterIdx,
chapterHref = chapters[targetChapterIdx].href,
chapterTitle = chapters[targetChapterIdx].title,
visualRules = visualRules,
bookId = book.id,
continuationHrefs = chapters[targetChapterIdx].continuationHrefs
)
}
_uiState.value = ReaderUiState(
isLoading = false,
book = book,
chapters = chapters,
currentChapterIndex = targetChapterIdx,
webChapterPayload = payload,
jumpHighlightSentenceIndex = jumpSentence
)
libraryRepo.updateReadingProgress(
bookId = book.id,
chapterIndex = targetChapterIdx,
sentenceIndex = if (jumpSentence >= 0) jumpSentence else book.currentSentenceIndex,
scrollOffset = book.scrollOffset,
totalChapters = chapters.size
)
preloadNeighborChapters(book, chapters, targetChapterIdx)
        refreshNarrativeConfig(bookId)
val ttsState = TtsStateHolder.state.value
if (!ttsState.isPlaying || ttsState.bookId == book.id) {
pushSessionToTts(book, chapters, targetChapterIdx, payload)
}
}
}
    /**
     * Parses the previous and next chapters in the background. Cancelled on every chapter
     * change so a fast flip through a table of contents does not parse the whole book.
     */
    private fun preloadNeighborChapters(
        book: BookEntity,
        chapters: List<EpubChapterSummary>,
        centerChapterIndex: Int
    ) {
        neighborPreloadJob?.cancel()
        neighborPreloadJob = viewModelScope.launch(Dispatchers.IO) {
            val visualRules = runCatching {
                app.pronunciationRepository.getEnabledRulesForReaderDisplay(book.id)
            }.getOrDefault(emptyList())
            fun payloadAt(index: Int): EpubParser.WebChapterPayload? {
                if (index !in chapters.indices) return null
                return runCatching {
                    EpubParser.loadChapterForWebView(
                        context = app,
                        fileKey = book.fileKey,
                        isDirectPath = book.isDirectPath,
                        chapterIndex = index,
                        chapterHref = chapters[index].href,
                        chapterTitle = chapters[index].title,
                        visualRules = visualRules,
                        bookId = book.id,
                        continuationHrefs = chapters[index].continuationHrefs
                    )
                }.getOrNull()
            }
            _prevChapterNeighbor.value = payloadAt(centerChapterIndex - 1)
            _nextChapterNeighbor.value = payloadAt(centerChapterIndex + 1)
        }
    }

fun selectChapter(
chapterIndex: Int,
startPlayingFromSentence: Int? = null,
jumpToEnd: Boolean = false,
initialAnchor: String? = null
) {
val current = _uiState.value
val book = current.book ?: return
if (chapterIndex !in current.chapters.indices) return
val ttsState = TtsStateHolder.state.value
val wasPlayingThisBook = ttsState.isPlaying && ttsState.sourceType == TtsSourceType.BOOK && ttsState.bookId == book.id
val autoSpeakSentence = startPlayingFromSentence ?: if (wasPlayingThisBook) 0 else null
viewModelScope.launch {
val summary = current.chapters[chapterIndex]
val payload = withContext(Dispatchers.IO) {
val visualRules = app.pronunciationRepository.getEnabledRulesForReaderDisplay(book.id)
EpubParser.loadChapterForWebView(
context = app,
fileKey = book.fileKey,
isDirectPath = book.isDirectPath,
chapterIndex = chapterIndex,
chapterHref = summary.href,
chapterTitle = summary.title,
visualRules = visualRules,
bookId = book.id,
continuationHrefs = summary.continuationHrefs
)
}
_uiState.value = _uiState.value.copy(
currentChapterIndex = chapterIndex,
webChapterPayload = payload,
jumpHighlightSentenceIndex = -1,
initialPageOnLoad = if (jumpToEnd) -1 else 0,
initialAnchorOnLoad = initialAnchor
)
libraryRepo.updateReadingProgress(
bookId = book.id,
chapterIndex = chapterIndex,
sentenceIndex = autoSpeakSentence ?: 0,
scrollOffset = 0,
totalChapters = current.chapters.size
)
pushSessionToTts(book, current.chapters, chapterIndex, payload)
preloadNeighborChapters(book, current.chapters, chapterIndex)
if (autoSpeakSentence != null) {
TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_PLAY_BOOK) {
putExtra(TtsPlaybackService.EXTRA_SENTENCE_INDEX, autoSpeakSentence)
}
}
}
}
fun syncChapterFromTts(ttsChapterIndex: Int) {
val current = _uiState.value
if (current.book == null || ttsChapterIndex == current.currentChapterIndex) return
if (ttsChapterIndex !in current.chapters.indices) return
viewModelScope.launch {
val summary = current.chapters[ttsChapterIndex]
val payload = withContext(Dispatchers.IO) {
val visualRules = app.pronunciationRepository.getEnabledRulesForReaderDisplay(current.book.id)
EpubParser.loadChapterForWebView(
context = app,
fileKey = current.book.fileKey,
isDirectPath = current.book.isDirectPath,
chapterIndex = ttsChapterIndex,
chapterHref = summary.href,
chapterTitle = summary.title,
visualRules = visualRules,
bookId = current.book.id,
continuationHrefs = summary.continuationHrefs
)
}
_uiState.value = _uiState.value.copy(
currentChapterIndex = ttsChapterIndex,
webChapterPayload = payload,
initialAnchorOnLoad = null
)
}
}
fun reloadCurrentChapterForRules() {
val current = _uiState.value
val book = current.book ?: return
val summary = current.chapters.getOrNull(current.currentChapterIndex) ?: return
viewModelScope.launch {
val payload = withContext(Dispatchers.IO) {
val visualRules = app.pronunciationRepository.getEnabledRulesForReaderDisplay(book.id)
EpubParser.loadChapterForWebView(
context = app,
fileKey = book.fileKey,
isDirectPath = book.isDirectPath,
chapterIndex = current.currentChapterIndex,
chapterHref = summary.href,
chapterTitle = summary.title,
visualRules = visualRules,
bookId = book.id,
continuationHrefs = summary.continuationHrefs
)
}
_uiState.value = _uiState.value.copy(
webChapterPayload = payload,
initialAnchorOnLoad = null
)
}
}
fun exportEditedEpub(
destinationUri: Uri,
metadata: com.example.export.EpubMetadataOverride? = null,
onResult: (EpubExportResult) -> Unit
) {
val book = _uiState.value.book ?: run {
onResult(EpubExportResult(success = false, errorMessage = "Book not loaded"))
return
}
viewModelScope.launch {
val visualRules = withContext(Dispatchers.IO) {
app.pronunciationRepository.getRulesForExport(book.id)
}
val result = EpubExporter.exportEditedEpubToUri(
context = app,
sourceFileKey = book.fileKey,
isDirectPath = book.isDirectPath,
bookId = book.id,
visualRules = visualRules,
destinationUri = destinationUri,
metadata = metadata
)
onResult(result)
}
}
    fun playFromSentence(sentenceIndex: Int) {
        val current = _uiState.value
        val book = current.book ?: return
        val payload = current.webChapterPayload ?: return
        _uiState.value = current.copy(jumpHighlightSentenceIndex = -1)
        pushSessionToTts(book, current.chapters, current.currentChapterIndex, payload)
        TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_PLAY_BOOK) {
            putExtra(TtsPlaybackService.EXTRA_SENTENCE_INDEX, sentenceIndex)
        }
    }

    fun stopTtsPlayback() {
        val current = _uiState.value
        val tts = TtsStateHolder.state.value
        val isThisBook = current.book != null &&
            tts.sourceType == TtsSourceType.BOOK &&
            tts.bookId == current.book.id
        val updatedBook = if (isThisBook && current.book != null && tts.chapterIndex == current.currentChapterIndex) {
            current.book.copy(
                currentChapterIndex = tts.chapterIndex,
                currentSentenceIndex = tts.sentenceIndex.coerceAtLeast(0)
            )
        } else {
            current.book
        }
        _uiState.value = current.copy(
            book = updatedBook,
            jumpHighlightSentenceIndex = -1
        )
        if (tts.isActive || tts.sourceType != TtsSourceType.NONE) {
            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_STOP)
        }
    }
private var pagedRatioJob: kotlinx.coroutines.Job? = null

/**
 * Where Paged mode was left, 0f..1f (Phase 15.6). Debounced: a page turn is a write, and a
 * fast flick would otherwise put a database write behind every page. [flushPagedRatio] is the
 * version to call when the reader is being left.
 */
fun savePagedRatio(ratio: Float) {
    val bookId = _uiState.value.book?.id ?: return
    pagedRatioJob?.cancel()
    pagedRatioJob = viewModelScope.launch {
        kotlinx.coroutines.delay(400)
        libraryRepo.updatePagedRatio(bookId, ratio)
    }
}

fun flushPagedRatio(ratio: Float) {
    val bookId = _uiState.value.book?.id ?: return
    pagedRatioJob?.cancel()
    pagedRatioJob = viewModelScope.launch {
        libraryRepo.updatePagedRatio(bookId, ratio)
    }
}

/**
 * Saves the scroll position as the reader scrolls, debounced.
 *
 * Saving only on the way out was the reason a swipe-away lost the place: the process can be
 * killed before a coroutine launched at ON_STOP ever runs. With this, the row is never more
 * than half a second behind, so whatever ends the session the position is already written.
 */
fun saveScrollProgressDebounced(scrollOffset: Int) {
    scrollSaveJob?.cancel()
    scrollSaveJob = viewModelScope.launch {
        kotlinx.coroutines.delay(500)
        saveScrollProgress(scrollOffset)
    }
}

fun saveScrollProgress(scrollOffset: Int) {
val current = _uiState.value
val book = current.book ?: return
if (current.chapters.isEmpty()) return
viewModelScope.launch {
libraryRepo.updateReadingProgress(
bookId = book.id,
chapterIndex = current.currentChapterIndex,
sentenceIndex = TtsStateHolder.state.value.takeIf { it.bookId == book.id }?.sentenceIndex
?: book.currentSentenceIndex,
scrollOffset = scrollOffset,
totalChapters = current.chapters.size
)
}
}
fun syncCurrentProgressToAudiobook(audiobook: AudiobookEntity, onReady: (Long) -> Unit) {
val current = _uiState.value
val curChapter = current.currentChapterIndex
val ttsState = TtsStateHolder.state.value
val curSentence = if (ttsState.isActive && ttsState.bookId == current.book?.id && ttsState.chapterIndex == curChapter) {
ttsState.sentenceIndex
} else {
current.jumpHighlightSentenceIndex.takeIf { it >= 0 }
?: current.book?.currentSentenceIndex
?: 0
}.coerceAtLeast(0)
if (ttsState.isPlaying) {
TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_PAUSE)
}
viewModelScope.launch {
val targetMs = withContext(Dispatchers.IO) {
val segments = audiobook.syncJsonPath?.let { path ->
SyncAlignmentSerializer.loadSegments(File(path))
}.orEmpty()
val matched = segments.firstOrNull {
it.chapterIndex == curChapter && it.sentenceIndex == curSentence
} ?: segments.firstOrNull {
it.chapterIndex == curChapter
}
if (matched != null) {
matched.startMs
} else {
val epubChTitle = current.chapters.getOrNull(curChapter)?.title.orEmpty()
val chapters = SyncAlignmentSerializer.decodeChapters(audiobook.chaptersJson)
val titleMatched = if (epubChTitle.isNotBlank()) {
chapters.firstOrNull { it.title.equals(epubChTitle, ignoreCase = true) }
} else null
(titleMatched ?: chapters.getOrNull(curChapter))?.startMs ?: audiobook.lastPositionMs
}
}.coerceIn(0L, audiobook.durationMs.coerceAtLeast(0L))
val syncTs = System.currentTimeMillis()
app.audiobookRepository.updatePlaybackProgress(audiobook.id, targetMs, syncTs)
current.book?.let { b ->
libraryRepo.updateReadingProgress(
bookId = b.id,
chapterIndex = curChapter,
sentenceIndex = curSentence,
scrollOffset = b.scrollOffset,
totalChapters = current.chapters.size.coerceAtLeast(1),
syncedAt = syncTs
)
}
M4bPlaybackService.sendAction(app, M4bPlaybackService.ACTION_LOAD_AND_PLAY) {
putExtra(M4bPlaybackService.EXTRA_BOOK_ID, audiobook.id)
putExtra(M4bPlaybackService.EXTRA_AUTO_PLAY, true)
putExtra(M4bPlaybackService.EXTRA_FORCE_RELOAD, true)
}
onReady(audiobook.id)
}
}
    private fun pushSessionToTts(
        book: BookEntity,
        chapters: List<EpubChapterSummary>,
        chapterIdx: Int,
        payload: EpubParser.WebChapterPayload
    ) {
TtsStateHolder.setSessionContent(
TtsSessionContent(
bookId = book.id,
bookTitle = book.title,
bookAuthor = book.author,
fileKey = book.fileKey,
isDirectPath = book.isDirectPath,
chapters = chapters,
currentChapterIndex = chapterIdx,
paragraphs = payload.paragraphs,
sentences = payload.sentences
)
)
if (TtsStateHolder.state.value.sourceType == TtsSourceType.NONE) {
TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_INIT_ENGINES)
}
}
fun updateReaderSettings(transform: (ReaderSettings) -> ReaderSettings) {
viewModelScope.launch {
prefsRepo.updateReaderSettings(transform)
}
}
fun importCustomFont(context: Context, uri: Uri) {
viewModelScope.launch {
withContext(Dispatchers.IO) {
runCatching {
val fontDir = File(context.filesDir, "custom_fonts").apply { mkdirs() }
val cursor = context.contentResolver.query(uri, null, null, null, null)
val name = cursor?.use {
val nameIndex = it.getColumnIndex(OpenableColumns.DISPLAY_NAME)
if (it.moveToFirst() && nameIndex != -1) it.getString(nameIndex) else null
} ?: "custom_font.ttf"
val destFile = File(fontDir, name)
context.contentResolver.openInputStream(uri)?.use { input ->
destFile.outputStream().use { output ->
input.copyTo(output)
}
}
refreshCustomFonts(context)
val fontNameWithoutExt = destFile.nameWithoutExtension
prefsRepo.updateReaderSettings {
it.copy(
fontFamily = ReaderFontFamily.CUSTOM,
customFontName = fontNameWithoutExt
)
                    }
                }
            }
        }
    }

    fun navigateToInternalLink(rawHref: String, onSameChapterAnchor: (String) -> Unit = {}) {
        val current = _uiState.value
        val currentHref = current.chapters.getOrNull(current.currentChapterIndex)?.href
        val (matchedIndex, anchorPart) = resolveInternalLinkTarget(
            rawHref = rawHref,
            currentChapterIndex = current.currentChapterIndex,
            currentChapterHref = currentHref,
            chapters = current.chapters
        )
        if (matchedIndex == -2) {
            if (!anchorPart.isNullOrBlank()) {
                onSameChapterAnchor(anchorPart)
            }
            return
        }
        if (matchedIndex >= 0 && matchedIndex != current.currentChapterIndex) {
            selectChapter(
                chapterIndex = matchedIndex,
                initialAnchor = anchorPart?.takeIf { it.isNotBlank() }
            )
        } else if (matchedIndex == current.currentChapterIndex && !anchorPart.isNullOrBlank()) {
            onSameChapterAnchor(anchorPart)
        }
    }

    /**
     * Runs the offline attribution engine on the chapter on screen.
     *
     * Manual only, by design: this is what the Analyze Chapter button calls, and nothing
     * else calls it. Playback and export reuse whatever it produced.
     */
    fun analyzeCurrentChapterCast(forceReanalyze: Boolean = true) {
        val current = _uiState.value
        val book = current.book ?: return
        val sentences = current.webChapterPayload?.sentences.orEmpty()
        if (sentences.isEmpty()) {
            _castingError.value = "This chapter has no speakable text to analyze."
            return
        }
        viewModelScope.launch {
            _isAnalyzingCast.value = true
            _castingError.value = null
            val ttsState = TtsStateHolder.state.value
            val currentSummary = current.chapters.getOrNull(current.currentChapterIndex)
            val chapterHref = currentSummary?.href.orEmpty()
            // The raw XHTML, so the pre-processor sees scene breaks and real paragraph tags
            // rather than the flattened text the reader renders.
            val rawXhtml = withContext(Dispatchers.IO) {
                if (chapterHref.isNotBlank()) {
                    EpubParser.loadChapterXhtmlRaw(
                        context = app,
                        fileKey = book.fileKey,
                        isDirectPath = book.isDirectPath,
                        chapterHref = chapterHref,
                        // A split chapter's later fragments hold half its dialogue; without
                        // them the cast is attributed from the first fragment alone.
                        continuationHrefs = currentSummary?.continuationHrefs.orEmpty()
                    )
                } else null
            } ?: current.webChapterPayload?.htmlWithSentenceSpans.orEmpty()

            val allVoices = ttsState.allMultiEngineVoices.ifEmpty { ttsState.availableVoices }
            val result = app.characterVoiceRepository.analyzeChapterManually(
                bookId = book.id,
                chapterIndex = current.currentChapterIndex,
                rawXhtml = rawXhtml,
                sentences = sentences,
                availableLocalVoices = allVoices,
                localeTag = ttsState.selectedLocaleTag,
                forceReanalyze = forceReanalyze
            )
            _isAnalyzingCast.value = false
            when (result) {
                is ChapterCastResult.Ready -> {
                    _castingError.value = null
                    _castCandidates.value = result.candidates
                    TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
                }
                is ChapterCastResult.Error -> _castingError.value = result.message
            }
        }
    }

    /**
     * Loads the saved setup for a book, so the sheet opens with what was chosen last time.
     *
     * Also restores the saved whole-book review list: a scan writes its candidates with
     * its record, so opening the book after a restart shows the same "Possible characters"
     * without scanning anything again.
     */
    fun refreshNarrativeConfig(bookId: Long) {
        if (bookId <= 0L) return
        viewModelScope.launch {
            _narrativeConfig.value = app.characterVoiceRepository.getNarrativeConfig(bookId)
            if (_castCandidates.value.isEmpty()) {
                _castCandidates.value =
                    app.characterVoiceRepository.loadWholeBookScan(bookId)?.candidates.orEmpty()
            }
        }
    }

    /**
     * Saves the setup and asks playback to reload the cast, so a change of narrator gender
     * takes effect without a second Analyze press.
     */
    fun saveNarrativeConfig(config: CastNarrativeConfig) {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            val ttsState = TtsStateHolder.state.value
            val allVoices = ttsState.allMultiEngineVoices.ifEmpty { ttsState.availableVoices }
            app.characterVoiceRepository.saveNarrativeConfig(
                bookId = bookId,
                config = config,
                availableLocalVoices = allVoices,
                localeTag = ttsState.selectedLocaleTag
            )
            _narrativeConfig.value = config
            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
        }
    }

    fun updateCharacter(character: BookCharacterEntity) {
        viewModelScope.launch {
            app.characterVoiceRepository.updateCharacter(character)
            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
        }
    }

    fun addManualCharacter(name: String, gender: String, archetype: String) {
        val bookId = _uiState.value.book?.id ?: return
        if (name.isBlank()) return
        viewModelScope.launch {
            val ttsState = TtsStateHolder.state.value
            val allVoices = ttsState.allMultiEngineVoices.ifEmpty { ttsState.availableVoices }
            app.characterVoiceRepository.addManualCharacter(
                bookId = bookId,
                name = name,
                gender = gender,
                archetype = archetype,
                availableLocalVoices = allVoices,
                localeTag = ttsState.selectedLocaleTag
            )
            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
        }
    }

    /** Promotes a reviewed candidate into the cast, with a voice picked for its gender. */
    fun promoteCastCandidate(candidate: CastCandidate) {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            val ttsState = TtsStateHolder.state.value
            val allVoices = ttsState.allMultiEngineVoices.ifEmpty { ttsState.availableVoices }
            val gender = when (candidate.gender) {
                Gender.MALE -> CharacterVoiceCatalog.GENDER_MALE
                Gender.FEMALE -> CharacterVoiceCatalog.GENDER_FEMALE
                else -> CharacterVoiceCatalog.GENDER_NEUTRAL
            }
            app.characterVoiceRepository.addManualCharacter(
                bookId = bookId,
                name = candidate.canonicalName,
                gender = gender,
                archetype = "Added from the review list",
                availableLocalVoices = allVoices,
                localeTag = ttsState.selectedLocaleTag
            )
            _castCandidates.value = _castCandidates.value
                .filterNot { it.canonicalName.equals(candidate.canonicalName, ignoreCase = true) }
            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
        }
    }

    /** "Ignore in this book": forgets the name now and in every later analysis of this book. */
    fun ignoreCastCandidate(candidate: CastCandidate) {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            app.characterVoiceRepository.ignoreCastCandidate(bookId, candidate.canonicalName)
            _castCandidates.value = _castCandidates.value
                .filterNot { it.canonicalName.equals(candidate.canonicalName, ignoreCase = true) }
            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
        }
    }

    /**
     * Applies a cast snapshot the reader picked from storage to the open book.
     *
     * The file is read and merged off the main thread; [onResult] runs on the main dispatcher with
     * the sentence to show, which is either the counts or what was wrong with the file.
     */
    fun importCastSnapshot(uri: Uri, onResult: (String) -> Unit) {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            val json = runCatching {
                app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            }.getOrNull()
            if (json.isNullOrBlank()) {
                onResult("Could not read that file.")
                return@launch
            }
            val result = app.characterVoiceRepository.importCastSnapshot(bookId, json)
            if (result.error.isBlank()) {
                TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
            }
            onResult(result.describe())
        }
    }

    /** Deletes every character for the open book, after the sheet has confirmed it. */
    fun clearCast() {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            app.characterVoiceRepository.clearCast(bookId)
            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
        }
    }

    /** Drops auto-detected characters that never speak; manual ones and their voices stay. */
    fun pruneWeakCast() {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            app.characterVoiceRepository.pruneWeakCharacters(bookId)
            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
        }
    }

    /**
     * Second entry point to the same whole-book scan the Library menu starts.
     *
     * Both screens hand it to [WholeBookCastService] rather than running it here, so the
     * scan survives the reader being closed and reports progress in a notification.
     */
    fun startWholeBookScan(forceReanalyze: Boolean = false) {
        val book = _uiState.value.book ?: return
        WholeBookCastService.start(app, book, forceReanalyze)
    }

    fun cancelWholeBookScan() {
        WholeBookCastService.cancel(app)
    }

    fun deleteCharacter(character: BookCharacterEntity) {
        viewModelScope.launch {
            app.characterVoiceRepository.deleteCharacter(character)
            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
        }
    }

    fun autoReassignVoices() {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            val ttsState = TtsStateHolder.state.value
            val allVoices = ttsState.allMultiEngineVoices.ifEmpty { ttsState.availableVoices }
            app.characterVoiceRepository.autoReassignVoices(
                bookId = bookId,
                availableLocalVoices = allVoices,
                localeTag = ttsState.selectedLocaleTag
            )
            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
        }
    }

    /** Speaks one character's line through their own engine, without moving the book. */
    fun testVoice(character: BookCharacterEntity) {
        TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_TEST_CHARACTER_VOICE) {
            putExtra(TtsPlaybackService.EXTRA_VOICE_LOCAL, character.localVoiceName)
            putExtra(TtsPlaybackService.EXTRA_ENGINE_LOCAL, character.localEnginePackage)
            putExtra(TtsPlaybackService.EXTRA_LOCALE, character.localLocaleTag)
            putExtra(TtsPlaybackService.EXTRA_FLOAT, character.pitchOffset)
            putExtra(TtsPlaybackService.EXTRA_RATE_OFFSET, character.rateOffset)
        }
    }

    companion object {
        /**
         * Resolves an internal EPUB link (relative path, resolved ASSET_BASE_URL, or #anchor).
         * Returns Pair(chapterIndex, anchorIdOrNull):
         *  - chapterIndex == -2 when the link is a pure same-page `#anchor`
         *  - chapterIndex == -1 when no matching spine chapter was found
         */
        internal fun resolveInternalLinkTarget(
            rawHref: String,
            currentChapterIndex: Int,
            currentChapterHref: String?,
            chapters: List<EpubChapterSummary>
        ): Pair<Int, String?> {
            val trimmed = rawHref.trim()
            if (trimmed.isBlank()) return -1 to null

            val withoutScheme = when {
                trimmed.startsWith(EpubParser.ASSET_BASE_URL) -> trimmed.removePrefix(EpubParser.ASSET_BASE_URL)
                trimmed.startsWith("about:blank#") -> "#" + trimmed.substringAfter("about:blank#")
                else -> trimmed
            }

            val parts = withoutScheme.split("#", limit = 2)
            val rawPath = parts.getOrNull(0).orEmpty().trim()
            val rawAnchor = parts.getOrNull(1)?.trim().orEmpty()
            val anchorPart = runCatching {
                URLDecoder.decode(rawAnchor, StandardCharsets.UTF_8.name())
            }.getOrDefault(rawAnchor).takeIf { it.isNotBlank() }

            if (rawPath.isBlank()) {
                return -2 to anchorPart
            }

            val decodedPath = runCatching {
                URLDecoder.decode(rawPath, StandardCharsets.UTF_8.name())
            }.getOrDefault(rawPath)
            val curHref = currentChapterHref.orEmpty()
            val currentDir = curHref.substringBeforeLast('/', "").let { if (it.isEmpty()) "" else "$it/" }

            val resolvedPath = if (trimmed.startsWith(EpubParser.ASSET_BASE_URL) || decodedPath.startsWith("/")) {
                EpubParser.normalizeZipPath(decodedPath)
            } else {
                EpubParser.normalizeZipPath("$currentDir$decodedPath")
            }

            val matched = chapters.indexOfFirst { ch ->
                ch.allHrefs.any { href ->
                    EpubParser.normalizeZipPath(href).equals(resolvedPath, ignoreCase = true)
                }
            }.takeIf { it >= 0 } ?: chapters.indexOfFirst { ch ->
                val normRaw = EpubParser.normalizeZipPath(decodedPath)
                ch.allHrefs.any { href ->
                    val normCh = EpubParser.normalizeZipPath(href)
                    normCh.equals(normRaw, ignoreCase = true) ||
                        normCh.endsWith("/$normRaw", ignoreCase = true) ||
                        normRaw.endsWith("/$normCh", ignoreCase = true) ||
                        File(normCh).name.equals(File(resolvedPath).name, ignoreCase = true)
                }
            }

            // A contents entry can point at a fragment that is no longer its own chapter.
            // The chapter is the same either way; the fragment just says where inside it to
            // land, so hand back the anchor the merged document gave that fragment.
            val chapter = chapters.getOrNull(matched)
            val anchorInsideChapter = if (chapter != null && anchorPart == null) {
                val ordinal = chapter.allHrefs.indexOfFirst { href ->
                    EpubParser.normalizeZipPath(href).equals(resolvedPath, ignoreCase = true)
                }
                if (ordinal > 0) continuationAnchorId(ordinal) else null
            } else null

            return matched to (anchorPart ?: anchorInsideChapter)
        }
    }
}