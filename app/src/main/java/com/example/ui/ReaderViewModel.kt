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
import com.example.attribution.CastVerificationPack
import com.example.attribution.ChapterScriptSharePack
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
import com.example.tts.TtsVoiceOption
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import org.json.JSONObject

data class FootnotePopupState(
    val bookId: Long,
    val chapterIndex: Int,
    val sessionId: Long,
    val label: String,
    val bodyText: String,
    val rawHref: String,
    val targetAnchor: String?,
    val isLoading: Boolean = false,
    val isTruncated: Boolean = false,
    val isComplexMediaOrLong: Boolean = false,
    val errorMessage: String? = null,
    val originAnchorId: String = "",
    val originSentenceIndex: Int = -1,
    val originScrollOffset: Int = 0,
    val originPagedRatio: Float = 0f,
    val originWasPagedMode: Boolean = false
)

data class FootnoteOriginState(
    val bookId: Long,
    val chapterIndex: Int,
    val sentenceIndex: Int = -1,
    val anchorId: String? = null,
    val scrollOffset: Int = 0,
    val pagedRatio: Float = 0f,
    val wasPagedMode: Boolean = false
)

data class ReaderUiState(
    val isLoading: Boolean = true,
    val book: BookEntity? = null,
    val chapters: List<EpubChapterSummary> = emptyList(),
    val currentChapterIndex: Int = 0,
    val webChapterPayload: EpubParser.WebChapterPayload? = null,
    val jumpHighlightSentenceIndex: Int = -1,
    val initialPageOnLoad: Int = 0,
    val initialAnchorOnLoad: String? = null,
    val errorMessage: String? = null,
    // These are a one-time seed for this particular open/navigation, not
    // the mutable/stale BookEntity held by the activity-scoped ViewModel.
    val readerSessionId: Long = 0L,
    val initialScrollOffset: Int = 0,
    val initialPagedRatio: Float = 0f,
    val navigationSeq: Long = 0L
)

class ReaderViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as LexiVoiceApplication
    private val libraryRepo = app.libraryRepository
    private val prefsRepo = app.preferencesRepository
    private val bookmarkDao = app.database.bookmarkDao()
    fun recordReaderForegroundTime(bookId:Long,millis:Long) {
        if(millis<=0L)return
        viewModelScope.launch(Dispatchers.IO) {
            try { app.database.readerBookProfileDao().recordReading(bookId,millis) }
            catch (e:kotlinx.coroutines.CancellationException) { throw e }
            catch (e:Exception) { android.util.Log.w("LexiReaderStats","Could not persist foreground reading time",e) }
        }
    }
    private val bookDao = app.database.bookDao()

    private val _uiState = MutableStateFlow(ReaderUiState())
    val uiState: StateFlow<ReaderUiState> = _uiState.asStateFlow()

    val readerSettings: StateFlow<ReaderSettings> = prefsRepo.readerSettings
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), ReaderSettings())

    private val _importedCustomFonts = MutableStateFlow<List<String>>(emptyList())
    val importedCustomFonts: StateFlow<List<String>> = _importedCustomFonts.asStateFlow()

    private val _searchQuery = MutableStateFlow("")
    val searchQuery: StateFlow<String> = _searchQuery.asStateFlow()

    private val _publisherFontInventory = MutableStateFlow<com.example.epub.EpubPublisherFontInventory?>(null)
    val publisherFontInventory: StateFlow<com.example.epub.EpubPublisherFontInventory?> = _publisherFontInventory.asStateFlow()
    private val _publisherFontLoading = MutableStateFlow(false)
    val publisherFontLoading: StateFlow<Boolean> = _publisherFontLoading.asStateFlow()
    private var publisherFontJob:Job?=null
    private var publisherFontGeneration=0L

    /** Only called by the expanded font chooser. Never scans on import/open/playback. */
    fun scanPublisherFontInventory() {
        val current=_uiState.value
        val book=current.book ?: return
        val chapter=current.chapters.getOrNull(current.currentChapterIndex) ?: return
        publisherFontJob?.cancel()
        val generation=++publisherFontGeneration
        _publisherFontLoading.value=true
        publisherFontJob=viewModelScope.launch {
            try {
                val result=withContext(Dispatchers.IO){
                    val contextJob=kotlin.coroutines.coroutineContext[Job]
                    EpubParser.scanPublisherFonts(app,book.fileKey,book.isDirectPath,chapter.allHrefs,
                        shouldContinue={contextJob?.isActive!=false})
                }
                if(generation==publisherFontGeneration && _uiState.value.book?.id==book.id)
                    _publisherFontInventory.value=result
            }finally{if(generation==publisherFontGeneration)_publisherFontLoading.value=false}
        }
    }

    private val _searchResults = MutableStateFlow<List<EpubParser.InBookSearchResult>>(emptyList())
    val searchResults: StateFlow<List<EpubParser.InBookSearchResult>> = _searchResults.asStateFlow()

    private val _isSearching = MutableStateFlow(false)
    val isSearching: StateFlow<Boolean> = _isSearching.asStateFlow()

    private val _footnotePopup = MutableStateFlow<FootnotePopupState?>(null)
    val footnotePopup: StateFlow<FootnotePopupState?> = _footnotePopup.asStateFlow()

    private val _footnoteOrigin = MutableStateFlow<FootnoteOriginState?>(null)
    val footnoteOrigin: StateFlow<FootnoteOriginState?> = _footnoteOrigin.asStateFlow()

    private var footnoteLookupJob: Job? = null
    private var footnoteLookupGeneration = 0L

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
        val names = com.example.data.prefs.ReaderFontFiles.names(dir)
        _importedCustomFonts.value = names
    }

    fun selectCustomFont(fontNameWithoutExt: String, bookId: Long = 0L) {
        updateReaderSettings(bookId) {
            it.copy(
                fontFamily = ReaderFontFamily.CUSTOM,
                customFontName = fontNameWithoutExt,
                typography = it.typography.withExplicitOverride(com.example.data.prefs.TypographyOverrideField.STORY_FONT)
            )
        }
    }

    fun deleteCustomFont(fontNameWithoutExt: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val dir = File(app.filesDir, "custom_fonts")
            dir.listFiles()?.filter { com.example.data.prefs.ReaderFontFiles.supported(it) && it.nameWithoutExtension == fontNameWithoutExt }?.forEach { it.delete() }
            refreshCustomFonts(app)
            prefsRepo.clearDeletedReaderFont(fontNameWithoutExt)
        }
    }

    private var inBookSearchJob:Job?=null
    private var searchGeneration=0L
    fun updateSearchQuery(query: String) {
        if(_searchQuery.value!=query) {
            searchGeneration++
            inBookSearchJob?.cancel()
            _isSearching.value=false
            _searchResults.value=emptyList()
        }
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
        inBookSearchJob?.cancel()
        val generation=++searchGeneration
        inBookSearchJob=viewModelScope.launch {
            _isSearching.value = true
            try {
                val hits = withContext(Dispatchers.IO) {
                    val jobContext=kotlin.coroutines.coroutineContext
                    val rules=app.pronunciationRepository.getRulesForExport(book.id)
                    EpubParser.searchBookChapters(
                        context = app,
                        fileKey = book.fileKey,
                        isDirectPath = book.isDirectPath,
                        chapters = current.chapters,
                        query = q,
                        visualRules=rules,
                        bookId=book.id,
                        shouldContinue={jobContext[kotlinx.coroutines.Job]?.isActive!=false}
                    )
                }
                if(generation==searchGeneration && _uiState.value.book?.id==book.id && _searchQuery.value.trim()==q)
                    _searchResults.value=hits
            } finally {
                if(generation==searchGeneration)_isSearching.value=false
            }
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

    // Only two parsed neighbour payloads are retained alongside the current chapter.
    // Both reading modes reuse them on navigation; Paged also uses them for its turn preview.
    private data class NeighborKey(
        val bookId: Long,
        val fileKey: String,
        val isDirectPath: Boolean,
        val index: Int,
        val href: String,
        val title: String,
        val continuationHrefs: List<String>,
        val visualRules: List<com.example.data.db.PronunciationRuleEntity>
    )
    // Published from Main as an immutable list, read by the IO parser. At most two entries.
    private val cachedNeighbors = ReaderNeighborCache<NeighborKey, EpubParser.WebChapterPayload>()

    private fun neighborKey(
        book: BookEntity, index: Int, chapter: EpubChapterSummary,
        rules: List<com.example.data.db.PronunciationRuleEntity>
    ) = NeighborKey(book.id, book.fileKey, book.isDirectPath, index, chapter.href,
        chapter.title, chapter.continuationHrefs.toList(), rules.toList())

    private fun clearNeighborWindow() {
        neighborPreloadJob?.cancel()
        cachedNeighbors.clear()
        _prevChapterNeighbor.value = null
        _nextChapterNeighbor.value = null
    }

    private fun loadReaderChapter(
        book: BookEntity, index: Int, chapter: EpubChapterSummary,
        rules: List<com.example.data.db.PronunciationRuleEntity>
    ): EpubParser.WebChapterPayload {
        val key = neighborKey(book, index, chapter, rules)
        cachedNeighbors.get(key)?.let {
            android.util.Log.d("LexiReaderRender", "chapter=$index prepared-cache hit")
            return it
        }
        android.util.Log.d("LexiReaderRender", "chapter=$index prepared-cache miss")
        return EpubParser.loadChapterForWebView(
            context = app, fileKey = book.fileKey, isDirectPath = book.isDirectPath,
            chapterIndex = index, chapterHref = chapter.href, chapterTitle = chapter.title,
            visualRules = rules, bookId = book.id, continuationHrefs = chapter.continuationHrefs, enableParagraphEditing = true
        )
    }

    /**
     * The benchmark owns disposable renderers and its own bounded neighbor cache.
     * Parse the same book/chapter via the production parser without invoking the
     * real chapter selection path (which writes history and changes the TTS session).
     * Do not mutate the shared neighbor cache or cancel ordinary reader preloads.
     */
    internal suspend fun loadBenchmarkChapter(
        bookId: Long, readerSessionId: Long, chapterIndex: Int
    ): EpubParser.WebChapterPayload? {
        val original = _uiState.value
        val book = original.book?.takeIf { it.id == bookId } ?: return null
        if (original.readerSessionId != readerSessionId) return null
        val chapter = original.chapters.getOrNull(chapterIndex) ?: return null
        val payload = withContext(Dispatchers.IO) {
            val rules = app.pronunciationRepository.getEnabledRulesForReaderDisplay(book.id)
            EpubParser.loadChapterForWebView(
                context = app, fileKey = book.fileKey, isDirectPath = book.isDirectPath,
                chapterIndex = chapterIndex, chapterHref = chapter.href, chapterTitle = chapter.title,
                visualRules = rules, bookId = book.id, continuationHrefs = chapter.continuationHrefs,
                enableParagraphEditing = true
            )
        }
        val now = _uiState.value
        if (now.book?.id != bookId || now.readerSessionId != readerSessionId ||
            now.currentChapterIndex != original.currentChapterIndex || payload.chapterIndex != chapterIndex ||
            payload.htmlWithSentenceSpans == "<html><body><p>Unable to render chapter.</p></body></html>")
            return null
        return payload
    }

    private val _prevChapterNeighbor = MutableStateFlow<EpubParser.WebChapterPayload?>(null)
    val prevChapterNeighbor: StateFlow<EpubParser.WebChapterPayload?> = _prevChapterNeighbor
    private val _nextChapterNeighbor = MutableStateFlow<EpubParser.WebChapterPayload?>(null)
    val nextChapterNeighbor: StateFlow<EpubParser.WebChapterPayload?> = _nextChapterNeighbor
    private var neighborPreloadJob: Job? = null
    // Main-thread navigation serial: old IO completions cannot replace a newer chapter.
    private var chapterRequestId = 0L
    private var scrollSaveJob: Job? = null
    private var lastScrollWriteJob: Job? = null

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
        occurrenceIndex: Int = 0,
        enabled: Boolean = true,
        wholeWordOnly:Boolean = true
    ) {
        val book = _uiState.value.book ?: return
        viewModelScope.launch {
            val saved = app.pronunciationRepository.saveEditedTermForBook(
                bookId = book.id,
                id = id,
                original = original,
                replacement = replacement,
                termScope = termScope,
                matchCase = matchCase,
                sentenceIndex = sentenceIndex,
                startOffset = startOffset,
                endOffset = endOffset,
                chapterKey = chapterKey,
                occurrenceIndex = occurrenceIndex,
                enabled = enabled,
                wholeWordOnly = wholeWordOnly,
                allowNewLocationAnchor = true
            )
            if (!saved) return@launch
            app.backupSyncRepository.scheduleAutoMirror()
            if (_uiState.value.book?.id == book.id) reloadCurrentChapterForRules()
        }
    }

    fun deleteEditedTerm(id: Long) {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            if (!app.pronunciationRepository.deleteEditedTermForBook(bookId, id)) return@launch
            app.backupSyncRepository.scheduleAutoMirror()
            if (_uiState.value.book?.id == bookId) reloadCurrentChapterForRules()
        }
    }

    fun setEditedTermEnabled(id: Long, enabled: Boolean) {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            if (!app.pronunciationRepository.setEditedTermEnabledForBook(bookId, id, enabled)) return@launch
            app.backupSyncRepository.scheduleAutoMirror()
            if (_uiState.value.book?.id == bookId) reloadCurrentChapterForRules()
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
        noteImage: String = "",
        highlightStyle: com.example.data.prefs.ReaderAnnotationStyle = com.example.data.prefs.ReaderAnnotationStyle.FILL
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
                    highlightAll = highlightAll,
                    highlightStyle = highlightStyle.name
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

    fun requestJumpToLocation(bookId: Long, chapterIndex: Int, sentenceIndex: Int, deferUntilOpen: Boolean = false) {
        val current = _uiState.value
        if (!deferUntilOpen && current.book?.id == bookId && !current.isLoading && current.chapters.isNotEmpty()) {
            val targetCh = chapterIndex.coerceIn(0, current.chapters.lastIndex)
            val safeSent = sentenceIndex.coerceAtLeast(0)
            val requestId = ++chapterRequestId
            if (targetCh == current.currentChapterIndex) {
                _uiState.value = current.copy(jumpHighlightSentenceIndex = safeSent)
            } else {
                viewModelScope.launch {
                    val summary = current.chapters[targetCh]
                    val payload = withContext(Dispatchers.IO) {
                        val visualRules = app.pronunciationRepository.getEnabledRulesForReaderDisplay(current.book.id)
                        loadReaderChapter(current.book, targetCh, summary, visualRules)
                    }
                    if (requestId != chapterRequestId || _uiState.value.book?.id != bookId) return@launch
                    _uiState.value = _uiState.value.copy(
                        currentChapterIndex = targetCh,
                        webChapterPayload = payload,
                        jumpHighlightSentenceIndex = safeSent,
                        initialPageOnLoad = 0,
                        initialAnchorOnLoad = null,
                        initialScrollOffset = 0,
                        initialPagedRatio = 0f
                    )
                    preloadNeighborChapters(current.book, current.chapters, targetCh)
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

    fun openBook(bookId: Long, readerSessionId: Long = 0L) {
        publisherFontGeneration++
        publisherFontJob?.cancel()
        _publisherFontLoading.value=false
        _publisherFontInventory.value=null
        searchGeneration++
        inBookSearchJob?.cancel()
        _isSearching.value=false
        _searchResults.value=emptyList()
        footnoteLookupGeneration++
        footnoteLookupJob?.cancel()
        _footnotePopup.value = null
        _footnoteOrigin.value = null
        if(_uiState.value.book?.id!=bookId)_searchQuery.value=""
        val requestId = ++chapterRequestId
        clearNeighborWindow()
        observeEditedTerms(bookId)
        _uiState.value = ReaderUiState(isLoading = true, readerSessionId = readerSessionId)
        viewModelScope.launch {
            // The previous composition already scheduled its final save just
            // before navigating back. Wait for it before reading Room again.
            scrollSaveJob?.cancel()
            lastScrollWriteJob?.join()
            pagedRatioJob?.join()
            if (requestId != chapterRequestId) return@launch
            val book = libraryRepo.getBookById(bookId)
            if (requestId != chapterRequestId) return@launch
            if (book == null) {
                _uiState.value = ReaderUiState(isLoading = false, errorMessage = "Book not found", readerSessionId = readerSessionId)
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

            if (requestId != chapterRequestId) return@launch
            val chapters = structure.chapters
            if (chapters.isEmpty()) {
                _uiState.value = ReaderUiState(
                    isLoading = false,
                    book = book,
                    errorMessage = "Could not parse chapters in this EPUB file.",
                    readerSessionId = readerSessionId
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
                val seed = ReaderViewportSeed.forOpen(
                    savedChapter = book.currentChapterIndex,
                    targetChapter = targetChapterIdx,
                    savedScrollOffset = book.scrollOffset,
                    savedPagedRatio = book.pagedRatio,
                    explicitJump = hasPendingJump
                )
                val jumpSentence = if (hasPendingJump) {
                    pendingJumpSentence.coerceAtLeast(0)
                } else if (book.currentSentenceIndex > 0 &&
                    book.currentChapterIndex == targetChapterIdx && !seed.hasVisualPosition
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
continuationHrefs = chapters[targetChapterIdx].continuationHrefs,
enableParagraphEditing = true
)
}
if (requestId != chapterRequestId) return@launch
_uiState.value = ReaderUiState(
isLoading = false,
book = book,
chapters = chapters,
currentChapterIndex = targetChapterIdx,
webChapterPayload = payload,
jumpHighlightSentenceIndex = jumpSentence,
readerSessionId = readerSessionId,
initialScrollOffset = seed.scrollOffset,
initialPagedRatio = seed.pagedRatio
)
libraryRepo.updateReadingProgress(
bookId = book.id,
chapterIndex = targetChapterIdx,
sentenceIndex = if (jumpSentence >= 0) jumpSentence else book.currentSentenceIndex,
scrollOffset = seed.scrollOffset,
totalChapters = chapters.size
)
if (requestId != chapterRequestId) return@launch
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
        clearNeighborWindow()
        neighborPreloadJob = viewModelScope.launch {
            val rules = withContext(Dispatchers.IO) {
                runCatching { app.pronunciationRepository.getEnabledRulesForReaderDisplay(book.id) }.getOrNull()
            } ?: return@launch
            // Next first: forward chapter navigation is the common case. Switching
            // chapters cancels the job; withContext cannot publish cancelled IO results.
            for (index in listOf(centerChapterIndex + 1, centerChapterIndex - 1)) {
                val chapter = chapters.getOrNull(index) ?: continue
                val payload = withContext(Dispatchers.IO) {
                    loadReaderChapter(book, index, chapter, rules)
                }
                val now = _uiState.value
                if (now.book?.id != book.id || now.currentChapterIndex != centerChapterIndex) return@launch
                if (payload.htmlWithSentenceSpans == "<html><body><p>Unable to render chapter.</p></body></html>") continue
                val key = neighborKey(book, index, chapter, rules)
                cachedNeighbors.put(key, payload)
                if (index < centerChapterIndex) _prevChapterNeighbor.value = payload
                else _nextChapterNeighbor.value = payload
            }
        }
    }

fun selectChapter(
chapterIndex: Int,
startPlayingFromSentence: Int? = null,
jumpToEnd: Boolean = false,
initialAnchor: String? = null,
restoredScrollOffset: Int = 0,
restoredPagedRatio: Float = 0f,
preserveFootnoteOrigin: Boolean = false,
allowTtsChapterRestart: Boolean = true
) {
val current = _uiState.value
val book = current.book ?: return
if (chapterIndex !in current.chapters.indices) return
footnoteLookupGeneration++
footnoteLookupJob?.cancel()
_footnotePopup.value = null
if (!preserveFootnoteOrigin) {
    _footnoteOrigin.value = null
}
val ttsState = TtsStateHolder.state.value
val wasPlayingThisBook = ttsState.isPlaying && ttsState.sourceType == TtsSourceType.BOOK && ttsState.bookId == book.id
val autoSpeakSentence = if (allowTtsChapterRestart) {
    startPlayingFromSentence ?: if (wasPlayingThisBook) 0 else null
} else null
val requestId = ++chapterRequestId
viewModelScope.launch {
val summary = current.chapters[chapterIndex]
val payload = withContext(Dispatchers.IO) {
val visualRules = app.pronunciationRepository.getEnabledRulesForReaderDisplay(book.id)
loadReaderChapter(book, chapterIndex, summary, visualRules)
}
if (requestId != chapterRequestId || _uiState.value.book?.id != book.id) return@launch
scrollSaveJob?.cancel()
lastScrollWriteJob?.join()
pagedRatioJob?.cancel()
pagedRatioJob?.join()
if (requestId != chapterRequestId || _uiState.value.book?.id != book.id) return@launch
if (allowTtsChapterRestart || !wasPlayingThisBook) {
    libraryRepo.updateReadingProgress(
        bookId = book.id,
        chapterIndex = chapterIndex,
        sentenceIndex = autoSpeakSentence ?: 0,
        scrollOffset = restoredScrollOffset.coerceAtLeast(0),
        totalChapters = current.chapters.size
    )
    libraryRepo.updatePagedRatio(
        book.id,
        if (jumpToEnd) 1f else restoredPagedRatio.coerceIn(0f, 1f)
    )
}
if (requestId != chapterRequestId || _uiState.value.book?.id != book.id) return@launch
_uiState.value = _uiState.value.copy(
currentChapterIndex = chapterIndex,
webChapterPayload = payload,
jumpHighlightSentenceIndex = -1,
initialPageOnLoad = if (jumpToEnd) -1 else 0,
initialAnchorOnLoad = initialAnchor,
initialScrollOffset = restoredScrollOffset.coerceAtLeast(0),
initialPagedRatio = 0f,
navigationSeq = _uiState.value.navigationSeq + 1L
).let { st ->
if (restoredPagedRatio > 0f) st.copy(initialPagedRatio = restoredPagedRatio.coerceIn(0f, 1f)) else st
}
if (allowTtsChapterRestart || !wasPlayingThisBook) {
    pushSessionToTts(book, current.chapters, chapterIndex, payload)
}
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
footnoteLookupGeneration++
footnoteLookupJob?.cancel()
_footnotePopup.value = null
val requestId = ++chapterRequestId
viewModelScope.launch {
val summary = current.chapters[ttsChapterIndex]
val payload = withContext(Dispatchers.IO) {
val visualRules = app.pronunciationRepository.getEnabledRulesForReaderDisplay(current.book.id)
loadReaderChapter(current.book, ttsChapterIndex, summary, visualRules)
}
if (requestId != chapterRequestId || _uiState.value.book?.id != current.book.id) return@launch
_uiState.value = _uiState.value.copy(
currentChapterIndex = ttsChapterIndex,
webChapterPayload = payload,
jumpHighlightSentenceIndex = -1,
initialPageOnLoad = 0,
initialAnchorOnLoad = null,
initialScrollOffset = 0,
initialPagedRatio = 0f,
navigationSeq = _uiState.value.navigationSeq + 1L
)
preloadNeighborChapters(current.book, current.chapters, ttsChapterIndex)
}
}
fun reloadCurrentChapterForRules() {
val current = _uiState.value
val book = current.book ?: return
val summary = current.chapters.getOrNull(current.currentChapterIndex) ?: return
clearNeighborWindow()
val requestId = ++chapterRequestId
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
continuationHrefs = summary.continuationHrefs,
enableParagraphEditing = true
)
}
if (requestId != chapterRequestId || _uiState.value.book?.id != book.id || _uiState.value.currentChapterIndex != current.currentChapterIndex) return@launch
_uiState.value = _uiState.value.copy(
webChapterPayload = payload,
initialAnchorOnLoad = null
)
preloadNeighborChapters(book, current.chapters, current.currentChapterIndex)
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
    val state = _uiState.value
    val bookId = state.book?.id ?: return
    val chapterIndex = state.currentChapterIndex
    val previousWrite = pagedRatioJob
    previousWrite?.cancel()
    pagedRatioJob = viewModelScope.launch {
        previousWrite?.join()
        kotlinx.coroutines.delay(400)
        val now = _uiState.value
        if (now.book?.id != bookId || now.currentChapterIndex != chapterIndex) return@launch
        libraryRepo.updatePagedRatio(bookId, ratio)
    }
}

fun flushPagedRatio(ratio: Float) {
    val bookId = _uiState.value.book?.id ?: return
    val previousWrite = pagedRatioJob
    previousWrite?.cancel()
    pagedRatioJob = viewModelScope.launch {
        previousWrite?.join()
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
/** Wait for the already-flushed viewport before taking or restoring a backup. */
suspend fun awaitViewportSaves() {
    scrollSaveJob?.join()
    lastScrollWriteJob?.join()
    pagedRatioJob?.join()
}

fun saveScrollProgressDebounced(scrollOffset: Int) {
    val state = _uiState.value
    val bookId = state.book?.id ?: return
    val chapterIndex = state.currentChapterIndex
    scrollSaveJob?.cancel()
    scrollSaveJob = viewModelScope.launch {
        kotlinx.coroutines.delay(500)
        val now = _uiState.value
        // A delayed scroll from the chapter underneath the transition cover
        // must never become the new chapter's saved position.
        if (now.book?.id != bookId || now.currentChapterIndex != chapterIndex) return@launch
        saveScrollProgress(scrollOffset)
    }
}

fun saveScrollProgress(scrollOffset: Int) {
val current = _uiState.value
val book = current.book ?: return
if (current.isLoading || current.chapters.isEmpty()) return
scrollSaveJob?.cancel()
val previousWrite = lastScrollWriteJob
lastScrollWriteJob = viewModelScope.launch {
previousWrite?.join()
libraryRepo.updateReadingProgress(
bookId = book.id,
chapterIndex = current.currentChapterIndex,
sentenceIndex = TtsStateHolder.state.value.takeIf {
    it.bookId == book.id && it.chapterIndex == current.currentChapterIndex
}?.sentenceIndex ?: book.currentSentenceIndex.takeIf { book.currentChapterIndex == current.currentChapterIndex } ?: 0,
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
fun updateReaderSettings(bookId: Long = 0L, transform: (ReaderSettings) -> ReaderSettings) {
viewModelScope.launch {
prefsRepo.updateReaderSettingsForBook(bookId, transform)
}
}
fun importCustomFont(context: Context, uri: Uri, bookId: Long = 0L) {
    viewModelScope.launch {
        val result=withContext(Dispatchers.IO) {
            runCatching {
                val fontDir = File(context.filesDir, "custom_fonts")
                val preflight = com.example.export.StoragePreflight.preflightFontImport(context, uri, fontDir)
                if (preflight is com.example.export.PreflightVerdict.Insufficient) {
                    throw com.example.export.LowStorageException(preflight.message)
                }
                val name=context.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use { cursor ->
                    val index=cursor.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                    if(cursor.moveToFirst() && index>=0)cursor.getString(index) else null
                }
                context.contentResolver.openInputStream(uri)?.use { input ->
                    com.example.data.prefs.ReaderFontFiles.importFont(fontDir,name,input)
                } ?: error("Unable to open selected font")
            }
        }
        result.fold(onSuccess={name->
            refreshCustomFonts(context)
            android.widget.Toast.makeText(context, "Imported font: $name", android.widget.Toast.LENGTH_SHORT).show()
        },onFailure={error->
            if(error is kotlinx.coroutines.CancellationException)throw error
            android.widget.Toast.makeText(context,error.message ?: "Could not import font",android.widget.Toast.LENGTH_LONG).show()
        })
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

    fun dismissFootnotePopup() {
        footnoteLookupGeneration++
        footnoteLookupJob?.cancel()
        _footnotePopup.value = null
    }

    fun clearFootnoteOrigin() {
        _footnoteOrigin.value = null
    }

    fun onFootnoteReferenceClicked(
        payloadJson: String,
        currentScrollOffset: Int,
        currentPagedRatio: Float,
        isPagedMode: Boolean
    ) {
        val current = _uiState.value
        val book = current.book ?: return
        val chapterIdx = current.currentChapterIndex
        val sessionId = current.readerSessionId
        val parsed = runCatching { JSONObject(payloadJson) }.getOrNull() ?: return
        val rawHref = parsed.optString("rawHref", "").trim()
        if (rawHref.isBlank()) return
        val label = parsed.optString("label", "Footnote").ifBlank { "Footnote" }
        val sameDocResolved = parsed.optBoolean("sameDocResolved", false)
        val sameDocFound = parsed.optBoolean("sameDocFound", false)
        val bodyText = parsed.optString("bodyText", "")
        val isTruncated = parsed.optBoolean("isTruncated", false)
        val isComplex = parsed.optBoolean("isComplex", false)
        val targetAnchor = parsed.optString("targetAnchor", "").takeIf { it.isNotBlank() }
        val originAnchorId = parsed.optString("originAnchorId", "").trim()
        val originSentenceIndex = parsed.optInt("originSentenceIndex", -1)

        footnoteLookupGeneration++
        footnoteLookupJob?.cancel()

        if (sameDocResolved) {
            val message = when {
                !sameDocFound -> "Footnote text could not be displayed inline."
                bodyText.isBlank() && isComplex -> "This note contains complex media or tables. Open the full note to view it."
                else -> bodyText
            }
            _footnotePopup.value = FootnotePopupState(
                bookId = book.id,
                chapterIndex = chapterIdx,
                sessionId = sessionId,
                label = label,
                bodyText = message,
                rawHref = rawHref,
                targetAnchor = targetAnchor,
                isLoading = false,
                isTruncated = isTruncated,
                isComplexMediaOrLong = isComplex || !sameDocFound,
                errorMessage = if (!sameDocFound) "Note unavailable inline." else null,
                originAnchorId = originAnchorId,
                originSentenceIndex = originSentenceIndex,
                originScrollOffset = currentScrollOffset.coerceAtLeast(0),
                originPagedRatio = currentPagedRatio.coerceIn(0f, 1f),
                originWasPagedMode = isPagedMode
            )
            return
        }

        val currentHref = current.chapters.getOrNull(chapterIdx)?.href
        val (matchedIndex, anchorPart) = resolveInternalLinkTarget(
            rawHref = rawHref,
            currentChapterIndex = chapterIdx,
            currentChapterHref = currentHref,
            chapters = current.chapters
        )
        val candidatePaths = buildCandidateNoteArchivePaths(
            rawHref = rawHref,
            currentChapterHref = currentHref,
            matchedChapter = current.chapters.getOrNull(matchedIndex)
        )
        val generation = ++footnoteLookupGeneration
        _footnotePopup.value = FootnotePopupState(
            bookId = book.id,
            chapterIndex = chapterIdx,
            sessionId = sessionId,
            label = label,
            bodyText = "",
            rawHref = rawHref,
            targetAnchor = anchorPart ?: targetAnchor,
            isLoading = true,
            originAnchorId = originAnchorId,
            originSentenceIndex = originSentenceIndex,
            originScrollOffset = currentScrollOffset.coerceAtLeast(0),
            originPagedRatio = currentPagedRatio.coerceIn(0f, 1f),
            originWasPagedMode = isPagedMode
        )
        footnoteLookupJob = viewModelScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                EpubParser.resolveCrossChapterNote(
                    context = app,
                    fileKey = book.fileKey,
                    isDirectPath = book.isDirectPath,
                    candidatePaths = candidatePaths,
                    rawHref = rawHref,
                    anchorId = anchorPart ?: targetAnchor,
                    defaultLabel = label
                )
            }
            val latest = _uiState.value
            if (generation != footnoteLookupGeneration ||
                latest.book?.id != book.id ||
                latest.currentChapterIndex != chapterIdx ||
                latest.readerSessionId != sessionId
            ) {
                return@launch
            }
            val fallbackBody = when {
                resolved.found && resolved.bodyText.isNotBlank() -> resolved.bodyText
                resolved.isComplexMediaOrLong -> "This note is large or contains media/tables. Open the full note to read it."
                else -> "Preview unavailable here. Open the full note to view it in context."
            }
            _footnotePopup.value = _footnotePopup.value?.copy(
                isLoading = false,
                bodyText = fallbackBody,
                isTruncated = resolved.isTruncated,
                isComplexMediaOrLong = resolved.isComplexMediaOrLong || !resolved.found,
                errorMessage = if (!resolved.found && !resolved.isComplexMediaOrLong) "Note target not found inline." else null
            )
        }
    }

    fun goToFullFootnote(
        onSameChapterAnchor: (String) -> Unit = {}
    ) {
        val popup = _footnotePopup.value ?: return
        val current = _uiState.value
        val book = current.book ?: return
        if (book.id != popup.bookId) {
            _footnotePopup.value = null
            return
        }
        val currentHref = current.chapters.getOrNull(current.currentChapterIndex)?.href
        val (matchedIndex, anchorPart) = resolveInternalLinkTarget(
            rawHref = popup.rawHref,
            currentChapterIndex = current.currentChapterIndex,
            currentChapterHref = currentHref,
            chapters = current.chapters
        )
        if (matchedIndex != -2 && matchedIndex !in current.chapters.indices) {
            _footnotePopup.value = popup.copy(
                errorMessage = "Full note chapter is outside the book's main reading sequence."
            )
            return
        }
        val origin = FootnoteOriginState(
            bookId = popup.bookId,
            chapterIndex = popup.chapterIndex,
            sentenceIndex = popup.originSentenceIndex,
            anchorId = popup.originAnchorId.takeIf { it.isNotBlank() },
            scrollOffset = popup.originScrollOffset,
            pagedRatio = popup.originPagedRatio,
            wasPagedMode = popup.originWasPagedMode
        )
        _footnoteOrigin.value = origin
        _footnotePopup.value = null

        if (matchedIndex == -2 || matchedIndex == current.currentChapterIndex) {
            val targetAnchor = anchorPart ?: popup.targetAnchor
            if (!targetAnchor.isNullOrBlank()) {
                onSameChapterAnchor(targetAnchor)
            }
        } else {
            selectChapter(
                chapterIndex = matchedIndex,
                initialAnchor = (anchorPart ?: popup.targetAnchor)?.takeIf { it.isNotBlank() },
                preserveFootnoteOrigin = true,
                allowTtsChapterRestart = false
            )
        }
    }

    fun returnToFootnoteOrigin(
        onSameChapterRestore: (anchorId: String?, scrollOffset: Int, pagedRatio: Float) -> Unit = { _, _, _ -> }
    ): Boolean {
        val origin = _footnoteOrigin.value ?: return false
        val current = _uiState.value
        val book = current.book ?: return false
        if (book.id != origin.bookId || origin.chapterIndex !in current.chapters.indices) {
            _footnoteOrigin.value = null
            return false
        }
        _footnoteOrigin.value = null
        if (origin.chapterIndex == current.currentChapterIndex) {
            onSameChapterRestore(origin.anchorId, origin.scrollOffset, origin.pagedRatio)
        } else {
            selectChapter(
                chapterIndex = origin.chapterIndex,
                initialAnchor = origin.anchorId,
                restoredScrollOffset = origin.scrollOffset,
                restoredPagedRatio = origin.pagedRatio,
                preserveFootnoteOrigin = false,
                allowTtsChapterRestart = false
            )
        }
        return true
    }

    fun handleFootnoteBacklink(
        rawHref: String,
        onSameChapterAnchor: (String) -> Unit = {},
        onSameChapterRestore: (anchorId: String?, scrollOffset: Int, pagedRatio: Float) -> Unit = { _, _, _ -> }
    ) {
        val current = _uiState.value
        val book = current.book ?: return
        val currentHref = current.chapters.getOrNull(current.currentChapterIndex)?.href
        val (matchedIndex, anchorPart) = resolveInternalLinkTarget(
            rawHref = rawHref,
            currentChapterIndex = current.currentChapterIndex,
            currentChapterHref = currentHref,
            chapters = current.chapters
        )
        val origin = _footnoteOrigin.value
        if (origin != null && origin.bookId == book.id && origin.chapterIndex in current.chapters.indices) {
            _footnoteOrigin.value = null
            val targetMatchesOriginChapter =
                (matchedIndex == -2 && origin.chapterIndex == current.currentChapterIndex) ||
                    matchedIndex == origin.chapterIndex ||
                    matchedIndex < 0
            val effectiveAnchor = anchorPart?.takeIf { it.isNotBlank() } ?: origin.anchorId
            if (targetMatchesOriginChapter) {
                if (origin.chapterIndex == current.currentChapterIndex) {
                    onSameChapterRestore(effectiveAnchor, origin.scrollOffset, origin.pagedRatio)
                } else {
                    selectChapter(
                        chapterIndex = origin.chapterIndex,
                        initialAnchor = effectiveAnchor,
                        restoredScrollOffset = origin.scrollOffset,
                        restoredPagedRatio = origin.pagedRatio,
                        preserveFootnoteOrigin = false,
                        allowTtsChapterRestart = false
                    )
                }
                return
            }
        }
        navigateToInternalLink(rawHref, onSameChapterAnchor)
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

    /** Builds the compact Share-for-AI prompt + JSON payload with real evidence snippets. */
    fun buildAiVerificationText(onReady: (String) -> Unit) {
        val book = _uiState.value.book ?: return
        viewModelScope.launch {
            val text = app.characterVoiceRepository.buildAiVerificationText(book.id, book.title)
            onReady(text)
        }
    }

    /** Reads a picked verification JSON/text file off the main thread and computes a safe diff. */
    fun parseVerificationImport(uri: Uri, onResult: (CastVerificationPack.DiffResult) -> Unit) {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (raw.isNullOrBlank()) {
                onResult(CastVerificationPack.DiffResult.Invalid("Could not read that file."))
                return@launch
            }
            onResult(app.characterVoiceRepository.parseVerificationDiff(bookId, raw))
        }
    }

    /** Applies only the user-approved categories/additions from an AI verification diff. */
    fun applyVerificationDiff(
        diff: CastVerificationPack.DiffResult.Ready,
        applyGenderUpdates: Boolean,
        applyMerges: Boolean,
        applyRemovals: Boolean,
        approvedAdditionKeys: Set<String>,
        applyAliasAdditions: Boolean = true,
        allowRemovingApprovedCharacters: Boolean = false,
        onResult: (String) -> Unit
    ) {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            val ttsState = TtsStateHolder.state.value
            val allVoices = ttsState.allMultiEngineVoices.ifEmpty { ttsState.availableVoices }
            val result = app.characterVoiceRepository.applyVerificationDiff(
                bookId = bookId,
                diff = diff,
                applyGenderUpdates = applyGenderUpdates,
                applyMerges = applyMerges,
                applyRemovals = applyRemovals,
                approvedAdditionKeys = approvedAdditionKeys,
                availableLocalVoices = allVoices,
                localeTag = ttsState.selectedLocaleTag,
                applyAliasAdditions = applyAliasAdditions,
                allowRemovingApprovedCharacters = allowRemovingApprovedCharacters
            )
            if (result.error.isBlank()) {
                TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
            }
            onResult(result.describe())
        }
    }

    /** Builds a hash-bound Share-for-AI prompt containing the current chapter's quotes and cast. */
    fun buildChapterAiShareText(onReady: (String) -> Unit) {
        val current = _uiState.value
        val book = current.book ?: return
        val sentences = current.webChapterPayload?.sentences.orEmpty()
        if (sentences.isEmpty()) {
            _castingError.value = "This chapter has no speakable text to share."
            return
        }
        viewModelScope.launch {
            val currentSummary = current.chapters.getOrNull(current.currentChapterIndex)
            val chapterHref = currentSummary?.href.orEmpty()
            val rawXhtml = withContext(Dispatchers.IO) {
                if (chapterHref.isNotBlank()) {
                    EpubParser.loadChapterXhtmlRaw(
                        context = app,
                        fileKey = book.fileKey,
                        isDirectPath = book.isDirectPath,
                        chapterHref = chapterHref,
                        continuationHrefs = currentSummary?.continuationHrefs.orEmpty()
                    )
                } else null
            } ?: current.webChapterPayload?.htmlWithSentenceSpans.orEmpty()
            val shareText = app.characterVoiceRepository.buildChapterAiShareText(
                bookId = book.id,
                bookTitle = book.title,
                chapterIndex = current.currentChapterIndex,
                chapterTitle = currentSummary?.title.orEmpty(),
                rawXhtml = rawXhtml,
                sentences = sentences
            )
            onReady(shareText)
        }
    }

    /** Reads and strictly validates a picked chapter speaker AI reply without modifying storage. */
    fun parseChapterAiImport(uri: Uri, onResult: (ChapterScriptSharePack.ImportResult) -> Unit) {
        val current = _uiState.value
        val book = current.book ?: return
        val sentences = current.webChapterPayload?.sentences.orEmpty()
        if (sentences.isEmpty()) {
            onResult(ChapterScriptSharePack.ImportResult.Invalid("This chapter has no readable text."))
            return
        }
        viewModelScope.launch {
            val raw = withContext(Dispatchers.IO) {
                runCatching {
                    app.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
                }.getOrNull()
            }
            if (raw.isNullOrBlank()) {
                onResult(ChapterScriptSharePack.ImportResult.Invalid("Could not read that file."))
                return@launch
            }
            val currentSummary = current.chapters.getOrNull(current.currentChapterIndex)
            val chapterHref = currentSummary?.href.orEmpty()
            val rawXhtml = withContext(Dispatchers.IO) {
                if (chapterHref.isNotBlank()) {
                    EpubParser.loadChapterXhtmlRaw(
                        context = app,
                        fileKey = book.fileKey,
                        isDirectPath = book.isDirectPath,
                        chapterHref = chapterHref,
                        continuationHrefs = currentSummary?.continuationHrefs.orEmpty()
                    )
                } else null
            } ?: current.webChapterPayload?.htmlWithSentenceSpans.orEmpty()
            onResult(
                app.characterVoiceRepository.parseChapterAiImport(
                    bookId = book.id,
                    chapterIndex = current.currentChapterIndex,
                    rawXhtml = rawXhtml,
                    sentences = sentences,
                    rawText = raw
                )
            )
        }
    }

    /** Applies validated AI chapter line updates as AI_VERIFIED and reloads live playback cast. */
    fun applyChapterAiImport(
        result: ChapterScriptSharePack.ImportResult.Ready,
        replaceUserApproved: Boolean,
        onResult: (String) -> Unit
    ) {
        val current = _uiState.value
        val bookId = current.book?.id ?: return
        if (current.currentChapterIndex != result.chapterIndex ||
            com.example.attribution.ChapterScriptSupport.computeChapterContentFingerprint(
                current.webChapterPayload?.sentences.orEmpty()
            ) != result.contentHash
        ) {
            onResult("Chapter changed. Reopen the AI reply preview and try again.")
            return
        }
        viewModelScope.launch {
            val applied = app.characterVoiceRepository.applyChapterAiImport(
                bookId = bookId,
                chapterIndex = result.chapterIndex,
                result = result,
                replaceUserApproved = replaceUserApproved
            )
            if (applied < 0) {
                onResult("Cast or chapter assignments changed. Reopen the AI reply preview.")
                return@launch
            }
            TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
            onResult("Applied $applied AI-verified quote update${if (applied == 1) "" else "s"}.")
        }
    }

    /** Updates the Narrator row's local voice directly and marks it user-customized. */
    fun updateNarratorVoice(voice: TtsVoiceOption) {
        val bookId = _uiState.value.book?.id ?: return
        viewModelScope.launch {
            val existing = app.characterVoiceRepository.getCharactersForBook(bookId)
                .firstOrNull { it.canonicalName.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true) }
            if (existing != null) {
                app.characterVoiceRepository.updateCharacter(
                    existing.copy(
                        localVoiceName = voice.name,
                        localEnginePackage = voice.enginePackage,
                        localLocaleTag = voice.localeTag,
                        pitchOffset = 1.0f,
                        rateOffset = 1.0f,
                        isUserCustomized = true
                    )
                )
                TtsPlaybackService.sendAction(app, TtsPlaybackService.ACTION_RELOAD_CAST)
            }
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

        internal fun buildCandidateNoteArchivePaths(
            rawHref: String,
            currentChapterHref: String?,
            matchedChapter: EpubChapterSummary?
        ): List<String> {
            val trimmed = rawHref.trim()
            if (trimmed.isBlank()) return emptyList()
            val withoutScheme = when {
                trimmed.startsWith(EpubParser.ASSET_BASE_URL) -> trimmed.removePrefix(EpubParser.ASSET_BASE_URL)
                trimmed.startsWith("about:blank#") -> "#" + trimmed.substringAfter("about:blank#")
                else -> trimmed
            }
            val rawPath = withoutScheme.substringBefore("#").trim()
            val candidates = linkedSetOf<String>()
            if (rawPath.isNotBlank() && !rawPath.contains("://")) {
                val decoded = runCatching {
                    URLDecoder.decode(rawPath, StandardCharsets.UTF_8.name())
                }.getOrDefault(rawPath)
                val currentDir = currentChapterHref.orEmpty().substringBeforeLast('/', "").let {
                    if (it.isEmpty()) "" else "$it/"
                }
                val relResolved = if (trimmed.startsWith(EpubParser.ASSET_BASE_URL) || decoded.startsWith("/")) {
                    EpubParser.normalizeZipPath(decoded)
                } else {
                    EpubParser.normalizeZipPath("$currentDir$decoded")
                }
                if (relResolved.isNotBlank() && !relResolved.startsWith("..")) candidates += relResolved
                val direct = EpubParser.normalizeZipPath(decoded)
                if (direct.isNotBlank() && !direct.startsWith("..")) candidates += direct
            }
            matchedChapter?.allHrefs?.forEach { href ->
                val norm = EpubParser.normalizeZipPath(href)
                if (norm.isNotBlank() && !norm.startsWith("..")) candidates += norm
            }
            return candidates.toList()
        }
    }
}