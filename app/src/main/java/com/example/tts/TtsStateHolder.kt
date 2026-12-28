package com.example.tts

import com.example.epub.EpubChapterSummary
import com.example.epub.ReaderParagraph
import com.example.epub.ReaderSentence
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

enum class SleepTimerMode {
    OFF,
    END_OF_CHAPTER,
    MINUTES
}

enum class TtsSourceType {
    NONE,
    BOOK,
    SCRATCHPAD
}

data class TtsEngineOption(
    val packageName: String,
    val label: String,
    /**
     * False when the reader switched this engine off in Settings.
     *
     * A disabled engine still appears in the Settings list — that is where the switch
     * lives, so hiding it would make the switch impossible to find again — but it is
     * never offered as a narration engine and never asked for its voices.
     */
    val isEnabled: Boolean = true
)

/**
 * What happened when one installed engine was asked for its voices.
 *
 * The picker needs this to show an engine that reported nothing: "no voices" and
 * "could not start" look identical in a voice list, and both used to look like the
 * engine was never installed at all.
 */
data class TtsEngineCatalog(
    val enginePackage: String,
    val engineLabel: String,
    val voiceCount: Int = 0,
    /** Voices on this engine that need a network connection. */
    val networkVoiceCount: Int = 0,
    /** Non-blank when the engine could not be started or refused to list voices. */
    val errorMessage: String = ""
)

data class TtsLanguageOption(
    val localeTag: String,
    val displayName: String,
    val voiceCount: Int
)

data class TtsVoiceOption(
    val name: String,
    val localeTag: String,
    val displayLocale: String,
    val isNetworkRequired: Boolean,
    val enginePackage: String = "",
    val engineLabel: String = ""
)

data class TtsPlaybackState(
    val isActive: Boolean = false,
    val isPlaying: Boolean = false,
    val isEngineReady: Boolean = false,
    val sourceType: TtsSourceType = TtsSourceType.NONE,
    val bookId: Long = -1L,
    val bookTitle: String = "",
    val bookAuthor: String = "",
    val fileKey: String = "",
    val isDirectPath: Boolean = false,
    val chapterIndex: Int = 0,
    val chapterCount: Int = 0,
    val chapterTitle: String = "",
    val sentenceIndex: Int = 0,
    val totalSentencesInChapter: Int = 0,
    val currentParagraphIndex: Int = 0,
    val currentParagraphText: String = "",
    val currentSentenceText: String = "",
    val speechRate: Float = 1.0f,
    val pitch: Float = 1.0f,
    val selectedEnginePackage: String = "",
    val selectedVoiceName: String = "",
    val selectedLocaleTag: String = "",
    val availableEngines: List<TtsEngineOption> = emptyList(),
    val availableLanguages: List<TtsLanguageOption> = emptyList(),
    val availableVoices: List<TtsVoiceOption> = emptyList(),
    val sleepTimerMode: SleepTimerMode = SleepTimerMode.OFF,
    val sleepRemainingMs: Long = 0L,
    val floatingPopupVisible: Boolean = false,
    val floatingPopupTemporarilyHidden: Boolean = false,
    val statusMessage: String = "",
    /**
     * Non-blank when the speech engine could not play — for example no voice
     * data is installed for the selected language, or synthesis failed. The UI
     * shows this as a banner with a one-tap route to install voice data.
     */
    val ttsErrorMessage: String = "",
    /** True when [ttsErrorMessage] means the language has no installed voice data. */
    val missingVoiceData: Boolean = false,
    /** True while narration assigns a voice per character. */
    val multiVoiceEnabled: Boolean = false,
    /** Who is speaking right now, for the docked bar. */
    val activeSpeakerName: String = "",
    val activeSpeakerGender: String = "",
    val activeSpeakerColorHex: String = "#C96528",
    val activeSpeakerVoiceLabel: String = "",
    val isAnalyzingChapter: Boolean = false,
    /** Set when a character voice could not start, so the sheet can offer a way out. */
    val multiVoiceErrorMessage: String = "",
    /** Every voice on every installed engine, for the cast picker. */
    val allMultiEngineVoices: List<TtsVoiceOption> = emptyList(),
    /** One entry per installed engine the picker was built from, with its load status. */
    val multiEngineCatalogs: List<TtsEngineCatalog> = emptyList(),
    /** Engines the reader has switched off; the Settings list shows them as Off. */
    val disabledEngines: Set<String> = emptySet()
) {
    /**
     * Clears session-specific book/transcript/speaker fields when returning to inactive [TtsSourceType.NONE],
     * while preserving installed engines, selected voice/rate/pitch, and user preferences (C4).
     */
    fun clearedForInactiveSession(): TtsPlaybackState = copy(
        isActive = false,
        isPlaying = false,
        sourceType = TtsSourceType.NONE,
        bookId = -1L,
        bookTitle = "",
        bookAuthor = "",
        fileKey = "",
        isDirectPath = false,
        chapterIndex = 0,
        chapterCount = 0,
        chapterTitle = "",
        sentenceIndex = 0,
        totalSentencesInChapter = 0,
        currentParagraphIndex = 0,
        currentParagraphText = "",
        currentSentenceText = "",
        sleepTimerMode = SleepTimerMode.OFF,
        sleepRemainingMs = 0L,
        floatingPopupVisible = false,
        floatingPopupTemporarilyHidden = false,
        statusMessage = "",
        ttsErrorMessage = "",
        missingVoiceData = false,
        activeSpeakerName = "",
        activeSpeakerGender = "",
        activeSpeakerVoiceLabel = "",
        isAnalyzingChapter = false,
        multiVoiceErrorMessage = ""
    )
}

data class TtsSessionContent(
    val bookId: Long,
    val bookTitle: String,
    val bookAuthor: String,
    val fileKey: String,
    val isDirectPath: Boolean,
    val chapters: List<EpubChapterSummary>,
    val currentChapterIndex: Int,
    val paragraphs: List<ReaderParagraph>,
    val sentences: List<ReaderSentence>
)

/**
 * One word paint instruction for the reader.
 *
 * [start]..[end] are character offsets inside the sentence span's textContent, in
 * UTF-16 units. A frame with [start] below zero means "clear the word paint"; the
 * sentence highlight is unaffected.
 */
data class WordPaintFrame(
    val sentenceIndex: Int,
    val start: Int,
    val end: Int,
    /** Playback generation this frame belongs to, so a stale frame can be dropped. */
    val generation: Int = 0
) {
    val isClear: Boolean get() = sentenceIndex < 0 || start < 0 || end <= start

    companion object {
        val CLEAR = WordPaintFrame(-1, -1, -1, 0)
    }
}

object TtsStateHolder {
    private val _state = MutableStateFlow(TtsPlaybackState())
    val state: StateFlow<TtsPlaybackState> = _state.asStateFlow()

    /**
     * Word paint runs on its own conflated stream.
     *
     * Putting it in [TtsPlaybackState] would emit a whole playback state — and with it a
     * notification rebuild and every Compose reader of the state — up to fifteen times a
     * second while a sentence is read.
     */
    private val _wordPaint = MutableStateFlow<WordPaintFrame?>(null)
    val wordPaint: StateFlow<WordPaintFrame?> = _wordPaint.asStateFlow()

    @Volatile
    var sessionContent: TtsSessionContent? = null
        private set

    fun updateState(transform: (TtsPlaybackState) -> TtsPlaybackState) {
        _state.update(transform)
    }

    fun setSessionContent(content: TtsSessionContent) {
        sessionContent = content
    }

    fun clearSessionContent() {
        sessionContent = null
    }

    fun setWordPaint(frame: WordPaintFrame?) {
        _wordPaint.value = frame
    }

    fun clearWordPaint() {
        _wordPaint.value = null
    }
}
