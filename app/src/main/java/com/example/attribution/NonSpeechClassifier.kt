package com.example.attribution

/**
 * Classifies quoted spans that are **not** spoken dialogue (system panels, term definitions,
 * book/technique titles, placeholders) and detects inner-thought cues so the speech allocator
 * never hands non-speech to a character or flips dialogue alternation on an internal thought.
 */
internal object NonSpeechClassifier {

    private val HAS_ALNUM = Regex("""[A-Za-z0-9]""")
    private val PANEL_LINE_START = Regex("""^\s*[\[\u3010]""")
    private val PANEL_KEYWORDS = Regex(
        """\b(?:Experience|Skill|Source\s+Energy|Literacy|Trait|Realm|Points|Breakthrough|Status|Level|HP|MP|STR|AGI|INT|Quest|Reward|Notification)\b|\+\d+""",
        RegexOption.IGNORE_CASE
    )
    private val PANEL_COUNTER = Regex("""\d+\s*/\s*\d+|\+\d+""")
    private val NOTICE_START = Regex("""^\s*[\[\(\u3010\uff08]""")
    private val TITLE_CUE = Regex(
        """\b(?:the\s+book|this\s+book|a\s+book|the\s+manual|the\s+scroll|the\s+technique|the\s+art|the\s+method|the\s+scripture|the\s+title|titled|entitled)\b\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val TITLE_SHAPE = Regex("""^(?:[A-Z][\w'\-]*\s*){1,6}$""")
    private val TERM_CUE = Regex(
        """\b(?:so-called|so\s+called|known\s+as|termed|the\s+word|the\s+phrase|the\s+term|referred\s+to\s+as)\s*$""",
        RegexOption.IGNORE_CASE
    )
    private val TERM_SHAPE = Regex("""^[A-Za-z0-9'\-]{1,20}(?:\s+[A-Za-z0-9'\-]{1,20}){0,3}$""")
    private val THOUGHT_CUE_STRICT = Regex(
        """\b(?:in\s+(?:his|her|their)\s+(?:heart|mind|thoughts)|inwardly|silently|secretly|in\s+silence|thought\s+to\s+(?:himself|herself|themselves))\b""",
        RegexOption.IGNORE_CASE
    )
    private val THOUGHT_VERB_ONLY = Regex(
        """\b(?:thought|mused|pondered|wondered|reflected|considered|recalled|remembered)\b""",
        RegexOption.IGNORE_CASE
    )
    private val ALOUD_VERB = Regex(
        """\b(?:said|asked|replied|answered|muttered|murmured|whispered|shouted|yelled|called|laughed|sighed|snorted|cried)\b""",
        RegexOption.IGNORE_CASE
    )
    private val SELF_MUTTER_TO_SELF = Regex(
        """\b(?:muttered|murmured|whispered|said)\s+to\s+(?:himself|herself|themselves)\b""",
        RegexOption.IGNORE_CASE
    )

    /**
     * Returns a non-speech class label when [quoteText] should stay with the narrator instead of
     * entering speaker attribution, or `null` when it is plausible character speech/thought.
     */
    fun classifyNonSpeech(quoteText: String, preContext: String, fullParagraph: String): String? {
        val inner = DialogueText.stripOuterQuotes(quoteText)
        if (inner.isEmpty() || !HAS_ALNUM.containsMatchIn(inner)) {
            return "empty_or_placeholder"
        }
        if (inner.startsWith('[') || inner.startsWith('\u3010') ||
            (inner.startsWith('(') && inner.endsWith(')')) ||
            (inner.startsWith('\uff08') && inner.endsWith('\uff09')) ||
            (NOTICE_START.containsMatchIn(inner) &&
                (inner.endsWith(']') || inner.endsWith('\u3011')))
        ) {
            return "bracketed_notice"
        }
        if (PANEL_LINE_START.containsMatchIn(fullParagraph) && PANEL_KEYWORDS.containsMatchIn(fullParagraph)) {
            return "panel_system"
        }
        if (PANEL_KEYWORDS.containsMatchIn(inner) && PANEL_COUNTER.containsMatchIn(inner)) {
            return "panel_system"
        }
        if (inner.startsWith('\u300A') || inner.endsWith('\u300B') ||
            inner.startsWith('\u300E') || inner.endsWith('\u300F')
        ) {
            return "title"
        }
        val tailPre = preContext.takeLast(45)
        if (TITLE_CUE.containsMatchIn(tailPre) && TITLE_SHAPE.matches(inner.trimEnd('.'))) {
            return "title"
        }
        if (TERM_CUE.containsMatchIn(tailPre) &&
            !inner.endsWith('!') && !inner.endsWith('?') && !inner.endsWith(',') &&
            TERM_SHAPE.matches(inner.trimEnd('.'))
        ) {
            return "term_reference"
        }
        return null
    }

    /**
     * True when the attribution context clearly describes an internal thought rather than spoken
     * dialogue. Muttering/whispering "to himself/herself" stays spoken speech.
     */
    fun isInnerThought(preContext: String, postContext: String, deliveryCue: String): Boolean {
        val combined = "${preContext.takeLast(60)} ${postContext.take(60)}"
        if (SELF_MUTTER_TO_SELF.containsMatchIn(combined)) return false
        if (THOUGHT_CUE_STRICT.containsMatchIn(combined)) return true
        val cue = deliveryCue.trim()
        if (cue.isNotEmpty() && THOUGHT_VERB_ONLY.matches(cue)) return true
        // Explicit post-quote/pre-quote thought verb without an accompanying speech verb.
        if (THOUGHT_VERB_ONLY.containsMatchIn(combined) && !ALOUD_VERB.containsMatchIn(combined)) {
            return true
        }
        return false
    }
}
