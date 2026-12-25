package com.example.attribution

import com.example.tts.SentenceSpeakerAssignment
import kotlin.math.exp

/**
 * Resolved gender of a character. `NEUTRAL` means "the evidence does not point either way"
 * and `UNKNOWN` means "never scored"; both are safe to fall back to a neutral voice.
 */
enum class Gender {
    MALE,
    FEMALE,
    NEUTRAL,
    UNKNOWN
}

/** Which pass of the pipeline produced a speaker assignment. Kept for debugging and UI badges. */
enum class AttributionMethod {
    /** Pass 1: an explicit speech verb with a named subject (`said Lin`, `Lin said`). */
    EXPLICIT_REGEX,
    /** Pass 2, Sieve B: the speaker performs a physical action next to the quote. */
    ACTION_BEAT,
    /** Pass 2, Sieve C: a pronoun in the tag resolved to the nearest compatible antecedent. */
    HOBBS_PRONOUN,
    /** Pass 3: the scene-scoped sequence decoder chose the globally best speaker. */
    VITERBI_HMM,
    /** `I said`, resolved through the configured first-person protagonist. */
    FIRST_PERSON,
    /** Narration, spoken by the narrator voice. */
    NARRATOR
}

/** One ordered block of chapter text. `isSceneBreak` marks `***`, `---`, `<hr/>` and blank blocks. */
data class ParagraphNode(
    val index: Int,
    val rawText: String,
    val isSceneBreak: Boolean = false
)

/** One spoken or narrated span, ready for per-speaker voice selection. */
data class DialogueSegment(
    val paragraphIndex: Int,
    val quoteIndex: Int,
    val sentenceIndices: List<Int> = emptyList(),
    val speaker: String,
    val gender: Gender,
    val confidence: Float,
    val text: String,
    val isDialogue: Boolean,
    val method: AttributionMethod
)

/** A character as persisted in `character_cast.json` and mirrored into Room. */
data class CharacterProfile(
    val canonicalName: String,
    val aliases: List<String> = emptyList(),
    val gender: Gender = Gender.NEUTRAL,
    val confidence: Float = 0.5f,
    val mentionCount: Int = 0,
    val archetype: String = "",
    val assignedVoiceId: String = "",
    val assignedEnginePackage: String = "",
    val assignedLocaleTag: String = "",
    val colorHex: String = "#C96528",
    /** Times this name sat beside a speech verb, summed across the chapters that found it. */
    val speechTagHits: Int = 0,
    /** Raw distance-weighted pronoun evidence, carried for book-wide Bayesian reconciliation. */
    val malePronounWeight: Double = 0.0,
    val femalePronounWeight: Double = 0.0,
    val neutralPronounWeight: Double = 0.0,
    val malePronounHits: Int = 0,
    val femalePronounHits: Int = 0,
    /** Up to 5 short real text snippets evidencing this character (used for optional AI verification). */
    val evidenceSnippets: List<String> = emptyList()
)

/**
 * Narrator voice, optional first-person protagonist / Main POV, and per-gender voice pool settings.
 *
 * All new fields default to backward-compatible values so older JSON snapshots parse cleanly.
 */
data class CastNarrativeConfig(
    val narratorGender: Gender = Gender.NEUTRAL,
    val firstPersonProtagonistName: String = "",
    val firstPersonProtagonistGender: Gender = Gender.NEUTRAL,
    /** When true, every male character reuses the first voice in [selectedMaleVoiceKeys] (or first eligible male voice). */
    val unifyMaleVoices: Boolean = false,
    /** User-selected TTS voice keys (`enginePackage::voiceName`) eligible for male auto-assignment. Empty = all available. */
    val selectedMaleVoiceKeys: List<String> = emptyList(),
    /** When true, every female character reuses the first voice in [selectedFemaleVoiceKeys] (or first eligible female voice). */
    val unifyFemaleVoices: Boolean = false,
    /** User-selected TTS voice keys (`enginePackage::voiceName`) eligible for female auto-assignment. Empty = all available. */
    val selectedFemaleVoiceKeys: List<String> = emptyList()
)

/** The whole persisted cast for one book. */
data class CharacterCast(
    val bookId: Long,
    val narrativeConfig: CastNarrativeConfig = CastNarrativeConfig(),
    val characters: List<CharacterProfile> = emptyList(),
    /**
     * Names the reader told the book to forget ("Ignore in this book").
     *
     * Persisted with the cast so the next chapter, the next analysis and the next cold
     * start all agree; without it, ignoring a false positive only lasted until the
     * engine ran again.
     */
    val ignoredNames: List<String> = emptyList()
)

/**
 * Persisted proof that a book was analysed from the first chapter to the last.
 *
 * Written only when a scan reaches the end, so its presence answers "has this book been
 * analysed?" — a cancelled or crashed scan leaves no record behind.
 */
data class CastScanRecord(
    val completedAt: Long = 0L,
    val chapterCount: Int = 0,
    val characterCount: Int = 0,
    /** Chapter list plus sizes: the same signature means the file has not changed. */
    val contentSignature: String = "",
    /**
     * Every name the scan found but did not promote, from all chapters.
     *
     * Stored with the record because the review list is a property of the whole book, not
     * of whichever chapter happened to be analysed last.
     */
    val candidates: List<CastCandidate> = emptyList()
)

/**
 * A name the engine found but did not promote into the cast.
 *
 * Candidates exist because a name in the narration is not the same thing as a character
 * who speaks: two chapters of a busy fantasy novel can produce eighty of them. They are
 * offered for review, with the line that triggered them, and never voiced until the
 * reader adds one.
 */
data class CastCandidate(
    val canonicalName: String,
    val aliases: List<String> = emptyList(),
    val gender: Gender = Gender.NEUTRAL,
    val confidence: Float = 0.5f,
    val mentionCount: Int = 0,
    /** The sentence the name was first found in. */
    val triggerLine: String = "",
    val firstParagraphIndex: Int = -1
)

/** One extracted speech quote with its stable ID, surrounding context, and overlapping reader sentence indices. */
data class QuoteExportEntry(
    val quoteId: Int,
    val paragraphIndex: Int,
    val quoteText: String,
    val preContext: String,
    val postContext: String,
    val speaker: String,
    val deliveryCue: String = "",
    val sentenceIndices: List<Int> = emptyList(),
    val isMixed: Boolean = false
)

/** Everything one chapter produces. */
data class ChapterAttributionResult(
    val segments: List<DialogueSegment>,
    val sentenceSpeakers: Map<Int, SentenceSpeakerAssignment>,
    val characters: List<CharacterProfile>,
    /** Names that were found but not promoted, for the reader to review. */
    val candidates: List<CastCandidate> = emptyList(),
    /** Stable extracted speech quotes mapped to their reader sentence indices. */
    val quotes: List<QuoteExportEntry> = emptyList()
)

// ---------------------------------------------------------------------------------------------
// Internal working types shared by the passes. Not part of the public surface.
// ---------------------------------------------------------------------------------------------

/**
 * A single quoted span with the narrative immediately before and after it, plus everything the
 * passes learn about who said it.
 *
 * `speaker == null` means "still unresolved"; `confidence` orders the evidence (1.0 is an explicit
 * speech-verb tag, 0.85 an action beat, 0.74 a resolved pronoun, below 0.70 a decoder guess).
 */
internal data class QuoteExtraction(
    val quoteId: Int,
    val paragraphIndex: Int,
    val sceneId: Int,
    val orderInParagraph: Int,
    val quoteText: String,
    val preContext: String,
    val postContext: String,
    val fullParagraphText: String,
    /** Character offsets of the quoted span inside [fullParagraphText], quotes included. */
    val startOffset: Int = 0,
    val endOffset: Int = 0,
    /** Offset of the speech tag that resolved this quote, used to order Hobbs antecedents. */
    var tagAnchorPosition: Int = -1,
    var speaker: String? = null,
    var rawTargetPronoun: String? = null,
    var deliveryCue: String = "",
    var confidence: Float = 0f,
    var method: AttributionMethod = AttributionMethod.NARRATOR,
    /** Characters addressed *inside* this quote; they can never be its speaker. */
    val excludedSpeakers: MutableSet<String> = linkedSetOf(),
    /** The other half of a `"…," he said, "…"` split quote in the same paragraph. */
    var splitPartnerQuoteId: Int? = null,
    /** True when the quoted span is a panel, title, term reference, or placeholder rather than speech. */
    var isNonSpeech: Boolean = false,
    var nonSpeechClass: String = "",
    /** True when the quote is an internal thought and must not flip spoken dialogue alternation. */
    var isInnerThought: Boolean = false
)

/**
 * Accumulated evidence for one character across the chapter.
 *
 * Pronoun evidence is stored as a distance-weighted double (`Σ 1/d`, spec §5.1) as well as raw hit
 * counts, because the two answer different questions: the weight drives the Bayesian score, the
 * count tells the UI how much support the decision actually has.
 */
internal data class CharacterEvidence(
    val rawName: String,
    var canonicalName: String = rawName,
    val aliases: MutableSet<String> = linkedSetOf(rawName),
    var mentionCount: Int = 0,
    var malePronounWeight: Double = 0.0,
    var femalePronounWeight: Double = 0.0,
    var neutralPronounWeight: Double = 0.0,
    var malePronounHits: Int = 0,
    var femalePronounHits: Int = 0,
    val detectedTitles: MutableSet<String> = linkedSetOf(),
    /** How often this name sat directly beside a speech verb: `said Lin`, `Lin said`. */
    var speechTagHits: Int = 0,
    /** Times this name was the subject or object of a speech verb: `said Japan`, `Japan said`. */
    var speechSubjectHits: Int = 0,
    /** Times this name was the object of a preposition: `in Japan`, `to Kyoto`. */
    var prepositionalMentions: Int = 0,
    /** Times this name stood on its own: `Japan's ports`, `Japan is large`. */
    var bareMentions: Int = 0,
    /** Times a person-verb sat immediately before or after this name. */
    var verbAdjacentHits: Int = 0,
    /** Times this name owned something: `Xiao Doubao's mother`. */
    var possessorHits: Int = 0,
    /** Times somebody addressed this name: `Stand aside, Elena.` */
    var addressedHits: Int = 0,
    /** True when the reader or the book's configuration already says this is a person. */
    var seededAsPerson: Boolean = false,
    /** The sentence the name first appeared in, shown when a candidate is reviewed. */
    var firstMentionLine: String = "",
    var firstParagraphIndex: Int = -1,
    /** Short real sentences mentioning/tagging this character (capped at 5 per chapter). */
    val evidenceSnippets: MutableList<String> = mutableListOf()
)

/**
 * How sure the cast is that one entry is right, from the evidence behind it.
 *
 * The gender decision alone was the whole score, and it is the wrong question on its own: it
 * says how sure the engine is of *her* versus *him*, not whether this is a character at all. A
 * name the text mentions a thousand times can score 0.68 because the pronouns never settled,
 * and the review list — sorted by confidence — buried a real character behind one-off nouns.
 *
 * So the score is the better of two answers: the gender decision, and how much evidence there is
 * that this name is somebody. The evidence term saturates, because the difference between forty
 * mentions and four hundred is not the difference between unsure and certain.
 */
internal object CastConfidence {

    /** Mentions at which the evidence alone is convincing; the curve is flat after it. */
    private const val SATURATION = 10.0

    /** A speech tag is worth more than a bare mention: it is the grammatical mark of a speaker. */
    private const val SPEECH_TAG_WEIGHT = 3

    fun of(genderConfidence: Float, mentions: Int, speechTags: Int): Float {
        val evidence = mentions.coerceAtLeast(0).toDouble() +
            SPEECH_TAG_WEIGHT * speechTags.coerceAtLeast(0).toDouble()
        val support = (1.0 - exp(-evidence / SATURATION)).toFloat()
        return maxOf(genderConfidence, support).coerceIn(0.5f, 0.99f)
    }
}

/**
 * The full log-odds breakdown behind one gender decision. Exposed internally so the score can be
 * explained (and asserted in tests) instead of being a single opaque number.
 *
 * Positive [logOdds] means female, negative means male.
 */
internal data class GenderDecision(
    val gender: Gender,
    val confidence: Float,
    val logOdds: Double,
    val priorLogOdds: Double = 0.0,
    val honorificLogOdds: Double = 0.0,
    val pronounLogOdds: Double = 0.0,
    val namePriorLogOdds: Double = 0.0,
    val morphologyLogOdds: Double = 0.0,
    val pronounWeightTotal: Double = 0.0
) {
    /** True when narrative pronouns (the primary signal) contributed anything at all. */
    val hasPronounEvidence: Boolean get() = pronounWeightTotal > 0.0
}

/**
 * What a saved character row keeps and what a fresh analysis may replace.
 *
 * The saved row used to win every count comparison (`maxOf(old, new)`), which meant an inflated
 * number written by an earlier version could never be repaired: re-analysing the book counted
 * less, the save kept the larger number, and the cast stayed ranked by a figure the text does not
 * support. The fresh analysis is the evidence; the saved row is a cache of it. So the count is
 * replaced, never merged.
 *
 * What the reader set by hand is a decision, not a cache, and is never replaced: the voice, the
 * engine, the locale, the pitch, and — for a row they edited — the confidence and the gender.
 */
internal object SavedCastUpgrade {

    /** The mention count a row should carry after an analysis that saw [fresh] mentions. */
    fun mentionCount(fresh: Int): Int = fresh.coerceAtLeast(1)

    /** The confidence a row should carry: the fresh one, unless the reader owns this row. */
    fun confidence(saved: Float, fresh: Float, userCustomized: Boolean): Float =
        if (userCustomized) saved else fresh
}
