package com.example.attribution

import java.util.Locale

/**
 * Every vocabulary table and regular expression the pipeline uses, in one place.
 *
 * Keeping these together matters more than it looks: a speech verb added here is picked up by the
 * Pass 1 tag matcher, by [NameLexicon.normalizeCandidateName] (which refuses to treat a verb as a
 * name) and by the sieve beat matcher at once, so the three can never drift apart.
 */
internal object SpeakerLexicon {

    /**
     * Speech verbs, past tense first (the common case in fiction) followed by the present forms
     * that third-person narration uses. Ordering inside the alternation does not matter because
     * every use is anchored on word boundaries.
     */
    val SPEECH_VERBS: List<String> = listOf(
        // neutral
        "said", "says", "say", "asked", "asks", "replied", "replies", "answered", "answers",
        "told", "tells", "added", "adds", "continued", "continues", "began", "begins",
        "explained", "explains", "announced", "announces", "declared", "declares", "stated",
        "states", "remarked", "remarks", "observed", "observes", "noted", "notes",
        "volunteered", "volunteers", "offered", "offers", "suggested", "suggests",
        "proposed", "proposes", "admitted", "admits", "confessed", "confesses", "conceded",
        "concedes", "agreed", "agrees", "confirmed", "confirms", "repeated", "repeats",
        "echoed", "echoes", "corrected", "corrects", "clarified", "clarifies",
        // volume / manner
        "whispered", "whispers", "muttered", "mutters", "murmured", "murmurs", "mumbled",
        "mumbles", "shouted", "shouts", "yelled", "yells", "screamed", "screams", "cried",
        "cries", "called", "calls", "hissed", "hisses", "rasped", "rasps", "croaked",
        "croaks", "drawled", "drawls", "purred", "purrs", "cooed", "coos", "chirped",
        "chirps", "piped", "pipes", "breathed", "breathes", "gasped", "gasps", "panted",
        "blurted", "blurts", "stammered", "stammers", "stuttered", "stutters",
        // emotion
        "snapped", "snaps", "snorted", "snorts", "laughed", "laughs", "chuckled",
        "chuckles", "giggled", "giggles", "groaned", "groans", "grunted", "grunts",
        "growled", "growls", "barked", "barks", "roared", "roars", "bellowed", "bellows",
        "sighed", "sighs", "sobbed", "sobs", "wept", "wails", "wailed", "exclaimed",
        "exclaims", "scoffed", "scoffs", "sneered", "sneers", "mocked", "mocks", "taunted",
        "taunts", "teased", "teases", "joked", "jokes", "retorted", "retorts", "countered",
        "counters", "objected", "objects", "protested", "protests", "complained",
        "complains", "whined", "whines", "grumbled", "grumbles", "challenged", "challenges",
        // directive / enquiry
        "insisted", "insists", "demanded", "demands", "ordered", "orders", "commanded",
        "commands", "pleaded", "pleads", "begged", "begs", "urged", "urges", "warned",
        "warns", "advised", "advises", "promised", "promises", "swore", "swears", "vowed",
        "vows", "denied", "denies", "interrupted", "interrupts", "interjected",
        "interjects", "inquired", "inquires", "queried", "queries", "questioned",
        "questions", "wondered", "wonders", "mused", "muses", "pondered", "ponders",
        "thought", "thinks", "intoned", "intones", "chanted", "chants"
    )

    val SPEECH_VERB_SET: Set<String> = SPEECH_VERBS.toSet()

    /**
     * Ordinary narration verbs whose subject is a person: `Xiao Doubao spoke`, `Lin Feng took the
     * cup`, `Elena set it down`. Not speech, not a gesture — just the plainest way a book says a
     * name is somebody who does things.
     *
     * This exists to answer one question: does the text ever use this word as a person? A place,
     * an adjective or a common noun is named, described and owned, but it is never the subject of
     * a verb. `Chinese medicine` and `Buddhist concept` fail here; `Xiao Doubao spoke` passes.
     */
    val NARRATION_VERBS: Set<String> = setOf(
        "spoke", "speak", "speaks", "talk", "talks", "talked", "moved", "moves", "ran", "run",
        "runs", "stopped", "stops", "waited", "waits", "knew", "knows", "saw", "see", "sees",
        "heard", "hears", "felt", "feels", "took", "takes", "gave", "gives", "held", "holds",
        "kept", "keeps", "left", "leaves", "came", "comes", "went", "goes", "got", "gets",
        "made", "makes", "did", "does", "opened", "opens", "closed", "closes", "entered",
        "enters", "reached", "reaches", "put", "puts", "let", "lets", "set", "sets", "started",
        "starts", "arrived", "arrives", "returned", "returns", "stayed", "stays", "decided",
        "decides", "wanted", "wants", "needed", "needs", "tried", "tries", "watched", "watches",
        "noticed", "notices", "remembered", "remembers", "understood", "understands", "believed",
        "believes", "hoped", "hopes", "prayed", "prays", "counted", "counts", "carried",
        "carries", "wore", "wears", "lay", "lies", "slept", "sits", "rose", "fell", "grew",
        "became", "seemed", "looked", "turned", "walked", "stood", "nodded", "smiled"
    )

    /** Alternation body for the tag regexes; every entry is a whole word. */
    val SPEECH_VERB_ALT: String = SPEECH_VERBS.sortedByDescending { it.length }.joinToString("|")

    /** Physical beats a character performs while speaking or just before/after a quote. */
    val ACTION_BEAT_VERBS: List<String> = listOf(
        "nodded", "nods", "shook", "shakes", "smiled", "smiles", "frowned", "frowns",
        "grinned", "grins", "scowled", "scowls", "glared", "glares", "stared", "stares",
        "stepped", "steps", "walked", "walks", "turned", "turns", "looked", "looks",
        "glanced", "glances", "gazed", "gazes", "stroked", "strokes", "clenched", "clenches",
        "raised", "raises", "lowered", "lowers", "crossed", "crosses", "folded", "folds",
        "leaned", "leans", "stood", "stands", "sat", "sits", "rose", "rises", "knelt",
        "bowed", "bows", "waved", "waves", "pointed", "points", "gestured", "gestures",
        "shrugged", "shrugs", "blinked", "blinks", "winked", "winks", "cleared", "clears",
        "narrowed", "narrows", "widened", "widens", "tilted", "tilts", "cocked", "cocks",
        "paused", "pauses", "hesitated", "hesitates", "drew", "draws", "sheathed",
        "unsheathed", "grabbed", "grabs", "seized", "seizes", "clutched", "clutches",
        "gripped", "grips", "slammed", "slams", "pounded", "pounds", "tapped", "taps",
        "rubbed", "rubs", "wiped", "wipes", "brushed", "brushes", "pushed", "pushes",
        "pulled", "pulls", "threw", "throws", "tossed", "tosses", "scoffed", "spat"
    )

    /** Beats that describe a state rather than an action, so they never identify a speaker. */
    val STATIVE_NON_SPEAKER_VERBS: Set<String> = setOf(
        "slept", "died", "vanished", "disappeared", "ignored"
    )

    /**
     * Beats that read as a *reaction* to the line just spoken: a face, a breath, a small gesture.
     * These are the ones that may sit in the paragraph after a quote and still identify its
     * speaker. Movement beats (bowed, left, stepped, turned) are deliberately absent, because they
     * usually describe somebody leaving rather than answering.
     */
    val REACTION_BEAT_VERBS: Set<String> = setOf(
        "nodded", "nods", "smiled", "smiles", "frowned", "frowns", "grinned", "grins",
        "scowled", "scowls", "glared", "glares", "stared", "stares", "blinked", "blinks",
        "winked", "winks", "shrugged", "shrugs", "sighed", "sighs", "snorted", "snorts",
        "chuckled", "chuckles", "laughed", "laughs", "groaned", "groans", "gasped",
        "winced", "winces", "trembled", "trembles", "shivered", "shivers", "paused",
        "pauses", "hesitated", "hesitates", "clenched", "clenches", "narrowed", "narrows",
        "raised", "raises", "rubbed", "rubs", "wiped", "wipes", "looked", "looks",
        "glanced", "glances", "gazed", "gazes", "shook", "shakes"
    )

    /**
     * Every verb that makes the word before or after it a person doing something.
     *
     * Declared after the three lists it joins: a property initialised from a later one reads as
     * empty, which would silently switch this test off.
     */
    val PERSON_VERB_SET: Set<String> = SPEECH_VERB_SET + ACTION_BEAT_VERBS.toSet() +
        REACTION_BEAT_VERBS + NARRATION_VERBS

    /**
     * Optional title prefix for a name phrase. Covers English titles, rank, and the xianxia /
     * wuxia / progression-fantasy vocabulary that the target books are full of.
     */
    val TITLE_PREFIX_ALT: String =
        "(?:(?:Senior|Junior|Martial|Grand|Great|High|First|Second|Third|Young|Old|Little|" +
            "Sect|Clan|Hall|Peak|Pavilion|Supreme|Heavenly|Demon|Immortal|Divine|Royal|Crown|" +
            "Vice|Inner|Outer|Core|Elder|Deputy|Acting)\\s+)?" +
            "(?:Elder|Master|Sister|Brother|Uncle|Aunt|Nephew|Niece|Patriarch|Matriarch|Ancestor|" +
            "Leader|Lord|Lady|Sir|Madam|Madame|Dame|Granny|Grandma|Grandpa|Nanny|Matron|Abbess|" +
            "Duke|Duchess|Count|Countess|Baron|Baroness|Marquis|Viscount|Dowager|" +
            "Prince|Princess|King|Queen|Emperor|Empress|Consort|Concubine|General|Captain|" +
            "Commander|Lieutenant|Sergeant|Officer|Prefect|Governor|Protector|Doctor|Dr\\.|" +
            "Professor|Prof\\.|Mr\\.|Mrs\\.|Ms\\.|Miss|Father|Mother|Saint|Saintess|Fairy|" +
            "Abbot|Monk|Daoist|Taoist|Disciple|Senior|Junior)"

    /** A name phrase: optional title prefix plus one to three capitalised words. */
    val NAME_PHRASE_PATTERN: String =
        """(?:$TITLE_PREFIX_ALT\s+)?[A-Z][a-zA-Z'’\-]{1,22}(?:\s+[A-Z][a-zA-Z'’\-]{1,22}){0,2}"""

    // -- Pass 1: explicit speech tags -----------------------------------------------------------

    /** `"…," he said` / `"…," she whispered` / `"…," I replied`. */
    val POST_PRONOUN_VERB_REGEX = Regex(
        """^[,.;:!?\s\u2014\u2013-]*\b(he|she|i|they)\s+($SPEECH_VERB_ALT)\b""",
        RegexOption.IGNORE_CASE
    )

    /** `"…," said he`. */
    val POST_VERB_PRONOUN_REGEX = Regex(
        """^[,.;:!?\s\u2014\u2013-]*\b($SPEECH_VERB_ALT)\s+(he|she)\b""",
        RegexOption.IGNORE_CASE
    )

    /** `"…," Elder Chen said` (adverb allowed: `said Lin softly`). */
    val POST_SUBJECT_VERB_REGEX = Regex(
        """^[,.;:!?\s\u2014\u2013-]*($NAME_PHRASE_PATTERN)\s+(?:[a-z]+ly\s+)?($SPEECH_VERB_ALT)\b"""
    )

    /** `"…," said Elder Chen`. */
    val POST_VERB_SUBJECT_REGEX = Regex(
        """^[,.;:!?\s\u2014\u2013-]*(?:[a-z]+ly\s+)?(?i:($SPEECH_VERB_ALT))\s+($NAME_PHRASE_PATTERN)"""
    )

    /** `Elder Chen said, "…"`. */
    val PRE_SUBJECT_VERB_REGEX = Regex(
        """($NAME_PHRASE_PATTERN)\s+(?:[a-z]+ly\s+)?(?i:($SPEECH_VERB_ALT))\s*[,:;]?\s*$"""
    )

    /** `He said, "…"` / `She whispered: "…"`. */
    val PRE_PRONOUN_VERB_REGEX = Regex(
        """\b(?i:(he|she|i))\s+(?:[a-z]+ly\s+)?(?i:($SPEECH_VERB_ALT))\s*[,:;]?\s*$"""
    )

    /** `"…," he said, turning away.` — the tag plus a trailing participial beat. */
    val POST_VERB_SUBJECT_PARTICIPLE_REGEX = Regex(
        """^[,.;:!?\s\u2014\u2013-]*(?i:($SPEECH_VERB_ALT))\s+($NAME_PHRASE_PATTERN)\s*,\s+[a-z]+ing\b"""
    )

    // -- Pass 2, Sieve A: vocatives --------------------------------------------------------------

    private val VOCATIVE_NAME_CAPTURE = """($NAME_PHRASE_PATTERN)"""

    val VOCATIVE_REGEXES: List<Regex> = listOf(
        // ", Marcus." / ", Marcus?" / ", Senior Sister Mei," anywhere in the quote
        Regex(""",\s+$VOCATIVE_NAME_CAPTURE\s*[.!?,;:]"""),
        // "Marcus, listen to me" — opening address
        Regex(
            """^$VOCATIVE_NAME_CAPTURE,\s+(?:[a-z]|I\b|you\b|we\b|don't\b|do\b|please\b|""" +
                """listen\b|wait\b|stop\b|look\b|come\b|what\b|why\b|how\b|where\b|when\b|""" +
                """who\b|tell\b|give\b|take\b|get\b|let\b)"""
        ),
        // "Marcus?" / "Marcus!" as a whole utterance or its opening
        Regex("""^$VOCATIVE_NAME_CAPTURE\s*[?!]"""),
        // "Hey Marcus", "Thank you, Elena", "Listen to me, Marcus"
        Regex(
            """\b(?i:hey|hello|hi|dear|listen|thank\s+you|thanks|sorry|forgive\s+me|""" +
                """pardon\s+me|excuse\s+me|goodbye|farewell|welcome|greetings|wait|stop|look|""" +
                """tell\s+me|answer\s+me),?\s*$VOCATIVE_NAME_CAPTURE\b"""
        ),
        // "you, Marcus" / "with you, Elena"
        Regex("""\b(?:you|for\s+you|with\s+you|to\s+you)\s*,\s*$VOCATIVE_NAME_CAPTURE\b"""),
        // "my dear Marcus" / "poor Elena"
        Regex("""\b(?:my\s+dear|dear|poor|old)\s+$VOCATIVE_NAME_CAPTURE\b""")
    )

    // -- Pass 2, Sieve B: action beats -----------------------------------------------------------

    private val ACTION_BEAT_ALT: String = ACTION_BEAT_VERBS.joinToString("|")

    val SUBJECT_ACTION_BEAT_REGEX = Regex(
        """($NAME_PHRASE_PATTERN)\s+(?:[a-z]+ly\s+)?(?i:($ACTION_BEAT_ALT))\b"""
    )

    val PRONOUN_ACTION_BEAT_REGEX = Regex(
        """\b(?i:(he|she))\s+(?:[a-z]+ly\s+)?(?i:($ACTION_BEAT_ALT))\b"""
    )

    // -- Name discovery --------------------------------------------------------------------------

    val CANDIDATE_PROPER_NAME_REGEX = Regex("""\b($NAME_PHRASE_PATTERN)\b""")

    val MALE_PRONOUN_TOKEN_REGEX = Regex("""\b(he|him|his|himself)\b""", RegexOption.IGNORE_CASE)
    val FEMALE_PRONOUN_TOKEN_REGEX = Regex("""\b(she|her|hers|herself)\b""", RegexOption.IGNORE_CASE)
    val NEUTRAL_PRONOUN_TOKEN_REGEX = Regex("""\b(they|them|their|theirs|themselves)\b""", RegexOption.IGNORE_CASE)

    // -- Word sets -------------------------------------------------------------------------------

    val PRONOUN_SET: Set<String> = setOf(
        "i", "me", "my", "mine", "myself",
        "you", "your", "yours", "yourself",
        "he", "him", "his", "himself",
        "she", "her", "hers", "herself",
        "it", "its", "itself",
        "we", "us", "our", "ours", "ourselves",
        "they", "them", "their", "theirs", "themselves",
        "who", "whom", "whose", "which", "that", "this", "these", "those"
    )

    val LEADING_STOPWORDS: Set<String> = setOf(
        "the", "a", "an", "and", "but", "or", "nor", "for", "yet", "so",
        "when", "while", "as", "after", "before", "until", "since", "because",
        "if", "unless", "though", "although", "even", "then", "now", "here",
        "there", "where", "sudden", "suddenly", "finally", "meanwhile",
        "however", "therefore", "moreover", "besides", "instead", "otherwise",
        "inside", "outside", "behind", "beside", "beyond", "above", "below",
        "under", "over", "across", "through", "toward", "towards", "upon",
        "with", "without", "from", "into", "onto", "only", "just",
        // Determiners, quantifiers and sentence-initial adverbs. Every English sentence starts
        // on a capital, so a run of capitalised tokens picks these up and glues them to the name
        // that follows: `Despite Ji-won` and `Several Pujis` were whole characters, each with
        // its own voice and half of a real character's lines.
        "despite", "several", "another", "having", "many", "most", "some", "any",
        "each", "every", "both", "either", "neither", "once", "twice", "later",
        "soon", "again", "almost", "likely", "clearly", "obviously", "perhaps",
        "maybe", "rather", "unlike", "against", "among", "during", "within",
        "along", "around", "past", "according", "regarding", "considering",
        "whether", "whereas", "whilst", "via", "plus", "versus", "near",
        "throughout", "whose",
        // Gerunds. `Allowing Inanna to speak` put "Allowing Inanna" in the cast of a real book,
        // beside "Inanna St" and with a third of her lines. A participle is narration, so it is
        // dropped and the name behind it is kept.
        "allowing", "letting", "noticing", "watching", "seeing", "hearing", "finding",
        "leaving", "keeping", "holding", "taking", "making", "giving", "getting", "turning",
        "looking", "smiling", "sighing", "shaking", "nodding", "pausing", "stopping",
        "starting", "continuing", "realising", "realizing", "deciding", "thinking", "feeling",
        "knowing", "wanting", "trying", "asking", "saying", "replying", "answering", "adding",
        "laughing", "crying", "shouting", "whispering", "muttering", "rising", "standing",
        "sitting", "walking", "running", "moving", "opening", "closing", "reaching", "pulling",
        "pushing", "drawing", "glancing", "staring", "frowning", "grinning", "shrugging",
        "blinking", "leaning", "bowing", "sensing", "ignoring"
    )

    /**
     * Counting words. A bare number or an ordinal label is a slot, a rank or a clone number —
     * `Twelve`, `Number Four` — and never a name. They are offered for review, not voiced.
     */
    val NUMBER_WORDS: Set<String> = setOf(
        "zero", "one", "two", "three", "four", "five", "six", "seven", "eight",
        "nine", "ten", "eleven", "twelve", "thirteen", "fourteen", "fifteen",
        "sixteen", "seventeen", "eighteen", "nineteen", "twenty", "thirty", "forty",
        "fifty", "sixty", "seventy", "eighty", "ninety", "hundred", "thousand",
        "first", "second", "third", "fourth", "fifth", "sixth", "seventh", "eighth",
        "ninth", "tenth", "eleventh", "twelfth", "dozen", "number", "no"
    )

    /**
     * Words that put a name inside a prepositional phrase: `in Japan`, `to Kyoto`, `from Sinuiju`.
     *
     * A person is named as the subject of a sentence and beside a speech verb; a place is named
     * as the object of a preposition. Counting the two is how a place is told from a person
     * without a gazetteer of every town in every book.
     */
    val PREPOSITIONS: Set<String> = setOf(
        "in", "on", "at", "to", "from", "into", "onto", "of", "for", "with", "by",
        "near", "across", "around", "through", "throughout", "toward", "towards", "via",
        "over", "under", "beneath", "beyond", "behind", "between", "among", "against",
        "inside", "outside", "within", "without", "along", "past", "off", "about",
        "after", "before", "during", "since", "until", "per", "despite", "upon",
        "above", "below", "beside", "besides"
    )

    val TRAILING_STOPWORDS: Set<String> = setOf(
        "and", "or", "but", "who", "whom", "whose", "which", "that", "as",
        "while", "when", "before", "after", "with", "without", "in", "on",
        "at", "to", "from", "by", "of", "for", "had", "has", "have", "was",
        "were", "is", "are", "did", "does", "would", "could", "should", "might"
    )

    val VOCATIVE_GREETINGS: Set<String> = setOf(
        "hey", "hello", "hi", "yes", "no", "well", "oh", "ah", "ugh", "alas",
        "wait", "stop", "listen", "look", "come", "go", "please", "thanks", "sorry"
    )

    /**
     * Words that look like names because they are capitalised but never are. Common nouns first,
     * then the fantasy vocabulary these books throw around, then the sentence-initial
     * prepositions and adverbs that only looked like names because they opened a sentence.
     */
    val NON_NAME_WORDS: Set<String> = setOf(
        "the", "and", "but", "for", "nor", "yet", "so", "not", "yes", "no",
        "what", "why", "how", "when", "where", "who", "which", "that", "this",
        "these", "those", "there", "here", "then", "now", "just", "only",
        "very", "too", "also", "even", "still", "already", "always", "never",
        "sometimes", "often", "perhaps", "maybe", "probably", "certainly",
        "surely", "indeed", "really", "actually", "suddenly", "finally",
        "quickly", "slowly", "quietly", "loudly", "softly", "gently",
        "chapter", "prologue", "epilogue", "part", "book", "volume", "section",
        "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
        "january", "february", "march", "april", "may", "june", "july", "august",
        "september", "october", "november", "december",
        // Interjections. A capitalised one opens a line and reads as a name: `Hmm,` and `Anyway,`
        // each held a whole speaking role in a real book, with fourteen and twenty-eight lines.
        "hmm", "hmmm", "huh", "mm", "mmm", "um", "uh", "ah", "ahh", "ahhh", "oh", "ohh", "eh",
        "hey", "hello", "hi", "yeah", "yep", "nope", "okay", "ok", "alright", "anyway", "anyways",
        "well", "wow", "whoa", "alas", "ugh", "hmph", "pfft", "ha", "haha", "ahem", "hush",
        "shh", "tsk", "phew", "oops", "yikes", "hooray",
        "everyone", "everybody", "someone", "somebody", "anyone", "anybody",
        "nobody", "nothing", "everything", "something", "anything",
        "one", "two", "three", "four", "five", "first", "second", "third",
        "heaven", "earth", "hell", "god", "gods", "sect", "clan", "empire",
        "kingdom", "palace", "temple", "hall", "pavilion", "peak", "mountain",
        "city", "town", "village", "forest", "river", "sea", "ocean",
        "narrator", "listen", "wait", "stop", "look", "run", "help", "silence",
        "gate", "gates", "door", "doors", "wall", "walls", "floor", "ground",
        "hero", "heroes", "villain", "awakener", "awakeners", "awakened", "awakening",
        "system", "system's", "level", "levels", "skill", "skills", "quest", "quests",
        "dungeon", "dungeons", "monster", "monsters", "beast", "beasts", "demon",
        "demons", "spirit", "spirits", "sword", "blade", "weapon", "armor", "shield",
        "cultivator", "cultivators", "disciple", "disciples", "master", "masters",
        "elder", "elders", "senior", "junior", "sects", "clans",
        // A rank, not a person: "the White Talent" is a classification a cultivator holds. It
        // reaches the review list through reviewOnlyCandidateName instead of the cast.
        "talent", "talents", "rank", "ranks",
        "family", "families", "guard", "guards", "soldier", "soldiers", "captain",
        "king", "kings", "queen", "prince", "princess", "lord", "lady", "sir", "madam",
        "father", "mother", "brother", "sister", "son", "daughter", "child", "children",
        "man", "men", "woman", "women", "boy", "girl", "person", "people", "crowd",
        "voice", "voices", "eyes", "hand", "hands", "head", "face", "heart", "body",
        "moment", "minute", "hour", "day", "night", "morning", "evening",
        "light", "dark", "darkness", "shadow", "shadows", "fire", "water", "wind",
        "stone", "blood", "death", "life", "world", "sky", "stars", "moon", "sun",
        "along", "above", "across", "after", "against", "around", "before", "behind",
        "below", "beneath", "beside", "between", "beyond", "during", "inside",
        "outside", "over", "under", "toward", "towards", "through", "within", "without",
        "again", "almost", "already", "away", "back", "down", "far",
        "forward", "however", "instead", "later", "meanwhile", "more", "most",
        "much", "next", "once", "otherwise", "soon", "such",
        "though", "together", "until", "upon", "while",
        "today", "tomorrow", "yesterday", "somehow"
    )

    /** Two-word titles that must be stripped before the core name is compared or scored. */
    val TWO_WORD_HONORIFICS: Set<String> = setOf(
        "senior sister", "junior sister", "martial sister",
        "senior brother", "junior brother", "martial brother",
        "martial uncle", "martial aunt", "martial nephew", "martial niece",
        "young master", "young miss", "young lady", "young lord",
        "old master", "old madam", "old ancestor", "old monster",
        "grand elder", "great elder", "high elder", "first elder", "second elder",
        "third elder", "sect master", "sect leader", "clan leader", "hall master",
        "peak master", "pavilion master", "crown prince", "crown princess",
        "imperial consort", "divine doctor", "inner disciple", "outer disciple",
        "core disciple", "deputy elder"
    )

    /** Single-word titles with the same job. */
    val SINGLE_WORD_HONORIFICS: Set<String> = setOf(
        "mr", "mrs", "ms", "miss", "mx", "dr", "doctor", "prof", "professor",
        "sir", "madam", "madame", "dame", "lord", "lady", "duke", "duchess",
        "count", "countess", "earl", "viscount", "baron", "baroness", "marquis",
        "dowager", "granny", "grandma", "grandmother", "grandpa", "grandfather",
        "nanny", "matron", "abbess", "abbot", "priestess", "mistress",
        "king", "queen", "prince", "princess", "emperor", "empress", "consort",
        "concubine", "elder", "master", "patriarch", "matriarch", "ancestor",
        "brother", "sister", "uncle", "aunt", "father", "mother",
        "captain", "general", "commander", "lieutenant", "sergeant", "admiral",
        "colonel", "major", "prefect", "governor", "protector", "saint", "saintess",
        "fairy", "monk", "daoist", "taoist"
    )

    /**
     * Head words that make a phrase a thing rather than a person: "Zhou Family", "Nascent Soul",
     * "Qiyun Realm", "Great Dao Simulator". A character's name never ends on one of these, and
     * cultivation vocabulary recurs more often than most of the cast, so mention counts cannot
     * separate them. Animal words are deliberately absent: "Hoen Crow" is a name.
     */
    val THING_HEAD_NOUNS: Set<String> = setOf(
        // A rank, not a person: "the White Talent" is a classification a cultivator holds. The
        // head-word test is what reads this set, which is why these have to live here as well as
        // in NON_NAME_WORDS.
        "talent", "talents", "rank", "ranks",
        "family", "families", "sect", "sects", "clan", "clans", "faction", "factions",
        "realm", "realms", "world", "worlds", "domain", "domains", "heaven", "heavens",
        "dao", "soul", "souls", "spirit", "spirits", "celestial", "celestials",
        "venerable", "venerables", "immortal", "immortals", "god", "gods", "goddess",
        "demon", "demons", "devil", "devils", "simulator", "incarnation", "regret",
        "essence", "energy", "universe", "luck", "divine", "artifact", "artifacts",
        "technique", "techniques", "art", "arts", "method", "methods", "scripture",
        "scriptures", "manual", "manuals", "pill", "pills", "elixir", "elixirs",
        "cauldron", "cauldrons", "formation", "formations", "array", "arrays",
        "talisman", "talismans", "treasure", "treasures", "tribulation", "tribulations",
        "evolution", "revolution", "catastrophe", "dynasty", "era", "age", "cycle",
        "emperor", "empress", "king", "queen", "prince", "princess", "lord", "lady",
        "master", "masters", "elder", "elders", "patriarch", "ancestor", "ancestors",
        "sword", "blade", "spear", "robe", "jade", "blood", "death", "life",
        "sky", "stars", "moon", "sun", "spring", "autumn", "winter", "summer",
        "night", "day", "morning", "evening", "eye", "eyes", "dice",
        "mountain", "mountains", "city", "cities", "town", "village", "forest",
        "river", "sea", "ocean", "valley", "cave", "temple", "pagoda", "tower",
        "gate", "gates", "palace", "palaces", "hall", "halls", "pavilion", "pavilions",
        "peak", "peaks", "kingdom", "kingdoms", "empire", "province", "provinces",
        "leopard", "dragon", "tiger", "phoenix", "serpent",
        // Cultivation vocabulary that recurs hundreds of times and picks up a line from a bad
        // attribution. Every one of these was a top-60 entry by mention count in a real book, so
        // no threshold would have removed them. The book-wide common-word test above is the
        // general fix; this list is the fast path for words that test cannot see.
        "law", "laws", "sense", "senses", "ability", "abilities", "beast", "beasts",
        "cultivation", "cultivator", "cultivators", "clone", "clones", "path", "abyss",
        "territory", "core", "cores", "refining", "qi", "chaos", "root", "roots",
        "ore", "karma", "ring", "rings", "wheel", "mahayana", "bitterness", "transmigration",
        "mortal", "mortals", "foundation", "underworld", "integration", "pressure",
        "perfection", "point", "points", "aura", "price", "year", "years", "space",
        "boat", "plate", "interstice", "mimicry", "slip", "covenant", "bureau", "furnace",
        "lighthouse", "lighthouses", "light", "shadow", "shadows", "shore", "pass",
        "room", "rooms", "office", "offices", "building", "buildings", "hospital", "clinic",
        "station", "store", "shop", "company", "agency", "library", "basement", "floor",
        "floors", "branch", "headquarters", "mart", "inc", "corp", "corporation", "name",
        "note", "notes", "worker", "workers", "tv", "cctv",
        "daos", "cultivate", "starfield", "starfields", "fortress", "federation",
        "pollution", "trampoline", "remnants", "border", "wilderness", "sovereign",
        "being", "beings"
    )

    /** Head words that make a phrase an organisation, never a person. */
    val FACTION_HEADS: Set<String> = setOf(
        "sect", "sects", "clan", "clans", "family", "families", "guild", "guilds",
        "alliance", "association", "order", "tribe", "league", "union", "empire",
        "kingdom", "dynasty", "court", "house", "school", "academy", "institute",
        "society", "legion", "army", "corps", "division", "squad", "team",
        "pavilion", "department"
    )

    /** Head words that make a phrase a place, never a person. */
    val PLACE_HEADS: Set<String> = setOf(
        "city", "cities", "town", "village", "capital", "province", "provinces",
        "region", "realm", "realms", "continent", "world", "worlds", "land", "domain",
        "mountain", "mountains", "peak", "peaks", "valley", "forest", "woods", "lake",
        "river", "sea", "ocean", "island", "desert", "plains", "plain", "cave",
        "cavern", "gate", "gates", "bridge", "road", "street", "market", "square",
        "palace", "palaces", "hall", "halls", "tower", "temple", "shrine", "monastery",
        "manor", "estate", "garden", "courtyard", "kingdom", "empire", "country",
        "north", "south", "east", "west"
    )

    /**
     * Gerunds a narration sentence can open on. A candidate that starts with one is the sentence
     * talking ("Ignoring Alya, he walked on"), not a name.
     */
    val NARRATIVE_GERUNDS: Set<String> = setOf(
        "following", "sensing", "watching", "ignoring", "saying", "speaking", "thinking",
        "feeling", "hearing", "seeing", "knowing", "doing", "going", "coming", "waiting",
        "running", "smiling", "laughing", "undergoing", "looking", "glancing", "nodding"
    )

    val HONORIFIC_ONLY_WORDS: Set<String> = SINGLE_WORD_HONORIFICS + setOf(
        "senior", "junior", "martial", "young", "old", "grand", "great", "supreme"
    )

    /**
     * Title gazetteer for the gender prior (spec §5.2). Longer phrases come first so
     * "senior sister" is matched as one term rather than as "sister".
     */
    val FEMALE_HONORIFICS: List<String> = listOf(
        "senior sister", "junior sister", "martial sister", "martial aunt", "martial niece",
        "young miss", "young lady", "old madam", "old woman", "crown princess", "imperial consort",
        "empress dowager", "mrs.", "mrs", "ms.", "ms", "miss", "madam", "madame", "dame", "lady",
        "mistress", "granny", "grandma", "grandmother", "nanny", "matron", "abbess", "priestess",
        "duchess", "countess", "baroness", "queen", "princess", "empress", "consort",
        "concubine", "matriarch", "saintess", "fairy", "sister", "aunt", "mother",
        "goddess", "girl", "daughter", "wife", "widow", "maiden", "damsel", "dowager"
    )

    val MALE_HONORIFICS: List<String> = listOf(
        "senior brother", "junior brother", "martial brother", "martial uncle",
        "martial nephew", "young master", "young lord", "old master", "old man", "crown prince",
        "mr.", "mr", "sir", "lord", "duke", "count", "earl", "viscount", "baron", "marquis",
        "grandpa", "grandfather", "abbot", "monk",
        "king", "prince", "emperor", "patriarch", "brother", "uncle", "father",
        "boy", "son", "husband", "widower"
    )

    /**
     * Common romanised Chinese surnames. In *Surname Given* order, the first token is the surname
     * and carries NO gender signal — treating `"Lin"` in `"Lin Qingyi"` as male biased every female
     * character of that family toward `MALE`.
     */
    val CHINESE_SURNAMES: Set<String> = setOf(
        "bai", "cai", "cao", "chen", "cheng", "cui", "deng", "ding", "dong", "du", "duan",
        "fan", "fang", "feng", "fu", "gao", "gu", "guo", "han", "he", "hong", "hou", "hu",
        "huang", "ji", "jia", "jiang", "jin", "kang", "kong", "lai", "lan", "lei", "li",
        "liang", "liao", "lin", "liu", "long", "lu", "luo", "ma", "mao", "meng", "mo", "mu",
        "ni", "ning", "ou", "pan", "peng", "qi", "qian", "qiao", "qin", "qiu", "qu", "ren",
        "ruan", "shao", "shen", "shi", "song", "su", "sun", "tan", "tang", "tao", "tian",
        "tong", "wan", "wang", "wei", "wen", "wu", "xia", "xiang", "xiao", "xie", "xin",
        "xiong", "xu", "xue", "yan", "yang", "yao", "ye", "yi", "yin", "ying", "yu", "yuan",
        "yue", "zeng", "zhang", "zhao", "zheng", "zhong", "zhou", "zhu", "zhuang", "zou"
    )

    /**
     * Generic unnamed role labels that should stay in review candidates rather than being
     * auto-promoted into the speaking cast as if they were unique individuals.
     */
    val GENERIC_ROLE_NAMES: Set<String> = setOf(
        "imperial guard", "royal guard", "city guard", "palace guard", "guard", "guards",
        "old man", "old woman", "old beggar", "old monk", "old taoist", "old daoist",
        "blind old man", "blind man", "blind woman", "beggar", "young miss", "young master",
        "young lady", "young man", "young woman", "martial saint", "martial artist",
        "taoist", "daoist", "monk", "priest", "priestess", "prefect", "protector",
        "commander", "general", "captain", "elder", "master", "sect leader", "sect master",
        "clan leader", "servant", "maid", "butler", "steward", "soldier", "bandit",
        "assassin", "spy", "messenger", "scout", "doctor", "physician", "shopkeeper",
        "innkeeper", "waiter", "driver", "coachman", "merchant", "villager", "bystander",
        "passerby", "onlooker", "stranger", "youth", "disciple", "narrator", "marquis",
        "duke", "prince", "princess", "emperor", "empress", "king", "queen", "minister",
        "official", "scholar", "hunter", "farmer", "fisherman", "child", "boy", "girl"
    )

    /**
     * Unambiguously gendered given names (Western + strongly gendered romanised names).
     * Common surnames and unisex tokens are deliberately excluded so surname-first names are never
     * mis-gendered.
     */
    val FEMALE_NAME_LEXICON: Set<String> = setOf(
        "elena", "elaina", "aria", "mei", "lyra", "claire", "clara", "sarah", "sara",
        "emma", "olivia", "sophia", "isabella", "mia", "charlotte", "amelia", "harper",
        "evelyn", "abigail", "emily", "elizabeth", "mila", "ella", "avery", "sofia",
        "camila", "scarlett", "victoria", "madison", "luna", "grace", "chloe",
        "penelope", "layla", "riley", "zoey", "nora", "lily", "eleanor", "hannah",
        "lillian", "addison", "aubrey", "ellie", "stella", "natalie", "zoe", "leah",
        "hazel", "violet", "aurora", "savannah", "audrey", "brooklyn", "bella",
        "skylar", "lucy", "paisley", "everly", "anna", "caroline", "nova", "genesis",
        "emilia", "kennedy", "samantha", "maya", "willow", "kinsley", "naomi", "aaliyah",
        "alice", "rachel", "rebecca", "jessica", "jennifer", "amanda",
        "melissa", "nicole", "michelle", "amy", "angela", "helen", "diana",
        "ruth", "rose", "iris", "ivy", "jade", "ruby", "pearl",
        "catherine", "katherine", "kate", "mary", "margaret", "anne", "jane", "susan"
    )

    val MALE_NAME_LEXICON: Set<String> = setOf(
        "marcus", "arthur", "john", "james", "robert", "michael",
        "william", "david", "richard", "joseph", "thomas", "charles", "christopher",
        "daniel", "matthew", "anthony", "mark", "donald", "steven", "paul", "andrew",
        "joshua", "kenneth", "kevin", "brian", "george", "edward", "ronald", "timothy",
        "jason", "jeffrey", "ryan", "jacob", "gary", "nicholas", "eric", "jonathan",
        "stephen", "larry", "justin", "scott", "brandon", "benjamin", "samuel", "gregory",
        "alexander", "frank", "patrick", "raymond", "jack", "dennis", "jerry", "tyler",
        "aaron", "jose", "adam", "henry", "nathan", "douglas", "zachary", "peter",
        "kyle", "walter", "ethan", "jeremy", "harold", "keith", "christian", "roger",
        "noah", "gerald", "carl", "terry", "sean", "austin", "lucas", "liam",
        "mason", "logan", "oliver", "elijah", "aiden", "jackson", "sebastian", "mateo",
        "owen", "wyatt", "luke", "jayden", "dylan", "grayson", "levi", "isaac", "gabriel",
        "julian", "leo", "jaxon", "lincoln", "victor", "vincent", "leon", "roland"
    )
}

/** What a name phrase denotes. UNKNOWN is a real answer: a bare name with no title and no
 * speaking record genuinely does not say, and it must not be forced into the cast as a person. */
enum class NameKind { PERSON, PLACE, FACTION, UNKNOWN }

/**
 * Pure text helpers around names. Everything here is deterministic and stateless so it can be
 * unit-tested directly and reused by every pass.
 */
internal object NameLexicon {

    private val WHITESPACE = Regex("""\s+""")

    private val TRIM_CHARS = charArrayOf(
        ',', '.', '!', '?', ';', ':', '"', '\'', '\u201C', '\u201D', '\u2018', '\u2019', '(', ')'
    )

    /**
     * Turns a raw captured phrase into a usable character name, or null when the phrase is not a
     * name at all. Strips wrapping punctuation, leading conjunctions/pronouns and trailing
     * particles and verbs, then refuses anything that is a known non-name word.
     */
    fun normalizeCandidateName(raw: String?): String? =
        cleanCandidate(raw)?.takeIf { !it.namesAThing }?.candidate

    /**
     * The phrase when it is name-shaped but names a thing rather than a person — "Chaos Gate",
     * "Zhou Family", "Qi Cultivator".
     *
     * These are offered to the reader for review and never voiced: the reader decides whether a
     * place or a family is a character, and one tap to dismiss is cheaper than a name that
     * vanishes from the book without a trace. Null for everything else, so a contraction, a
     * pronoun or a lowercase word still never reaches the list.
     */
    fun reviewOnlyCandidateName(raw: String?): String? =
        cleanCandidate(raw)?.takeIf { it.namesAThing }?.candidate

    /** A phrase that survived cleaning, and whether it names a thing instead of a person. */
    private data class CleanedCandidate(val candidate: String, val namesAThing: Boolean)

    private fun cleanCandidate(raw: String?): CleanedCandidate? {
        if (raw.isNullOrBlank()) return null
        val collapsed = raw.replace(WHITESPACE, " ").trim().trim(*TRIM_CHARS)
        if (collapsed.length < 2) return null

        // Possessives first, so "Xu Shang's" and "Alliance's Xu Shang" are read as "Xu Shang"
        // rather than arriving as two more characters beside it.
        val base = stripPossessive(collapsed)
        if (base.length < 2) return null
        // A contraction is a verb form wearing a capital, and it survives every other test:
        // "I'd" and "I'm" were the top two entries by mention count in a real book.
        if (CONTRACTION_TAIL.containsMatchIn(base)) return null

        val rawTokens = base.split(' ').filter { it.isNotBlank() }
        val trimmedTokens = rawTokens.dropWhile { token ->
            val low = token.lowercase(Locale.ROOT).trimEnd('.')
            low in SpeakerLexicon.LEADING_STOPWORDS || low in SpeakerLexicon.PRONOUN_SET
        }.takeWhile { token ->
            val low = token.lowercase(Locale.ROOT).trimEnd('.')
            low !in SpeakerLexicon.TRAILING_STOPWORDS && low !in SpeakerLexicon.SPEECH_VERB_SET
        }
        if (trimmedTokens.isEmpty() || trimmedTokens.size > 4) return null

        // A sentence opening on a gerund is narration, not a name: "Ignoring Alya, he left".
        if (trimmedTokens.first().lowercase(Locale.ROOT).trimEnd('.') in SpeakerLexicon.NARRATIVE_GERUNDS) {
            return null
        }
        val candidate = trimmedTokens.joinToString(" ")
        val lower = candidate.lowercase(Locale.ROOT)

        // A phrase whose head word is a thing is a thing: "Zhou Family", "Nascent Soul", "Qiyun
        // Realm". These outrank most of the cast by mention count, so frequency cannot catch them.
        // Refused as a character, still offered for review.
        if (trimmedTokens.last().lowercase(Locale.ROOT).trimEnd('.') in SpeakerLexicon.THING_HEAD_NOUNS) {
            return CleanedCandidate(candidate, namesAThing = true)
        }

        // A counting word names a slot, a rank or a clone number, never a person: `Twelve`,
        // `Number Four`. Refused as a character, still offered for review.
        if (trimmedTokens.all { it.lowercase(Locale.ROOT).trimEnd('.') in SpeakerLexicon.NUMBER_WORDS }) {
            return CleanedCandidate(candidate, namesAThing = true)
        }

        if (lower in SpeakerLexicon.NON_NAME_WORDS) return CleanedCandidate(candidate, namesAThing = true)
        if (lower in SpeakerLexicon.PRONOUN_SET) return null
        if (lower in SpeakerLexicon.SPEECH_VERB_SET) return null

        // "Chapter One", "Gates of the city" and "Along the road" are capitalised for grammar,
        // not because they are names: check the core name once any title is stripped, so
        // "Elder Lin" still survives ("elder" is a title) while "Chapter One" does not.
        val coreFirstToken = stripLeadingHonorific(candidate)
            .split(' ')
            .firstOrNull()
            ?.lowercase(Locale.ROOT)
            .orEmpty()
        if (coreFirstToken in SpeakerLexicon.NON_NAME_WORDS) {
            return CleanedCandidate(candidate, namesAThing = true)
        }
        if (coreFirstToken in SpeakerLexicon.LEADING_STOPWORDS) return null

        // Plurals of common nouns ("gates", "awakeners", "heroes"): collapse first so a single
        // entry in NON_NAME_WORDS covers both forms.
        if (lower.endsWith("s") && lower.length > 3) {
            val singular = when {
                lower.endsWith("ies") -> lower.dropLast(3) + "y"
                lower.endsWith("es") -> lower.dropLast(2)
                else -> lower.dropLast(1)
            }
            if (singular in SpeakerLexicon.NON_NAME_WORDS ||
                lower.dropLast(1) in SpeakerLexicon.NON_NAME_WORDS
            ) {
                return CleanedCandidate(candidate, namesAThing = true)
            }
        }
        if (trimmedTokens.size == 1 && lower in SpeakerLexicon.HONORIFIC_ONLY_WORDS) return null
        if (!trimmedTokens.first()[0].isUpperCase()) return null
        return CleanedCandidate(candidate, namesAThing = false)
    }

    /**
     * `Xu Shang's` -> `Xu Shang`; `Alliance's Xu Shang` -> `Xu Shang`.
     *
     * The name pattern accepts an apostrophe inside a token, so a possessive is captured as part of
     * the name and becomes a character of its own. Everything after the last possessive is the real
     * name; the part before it is a different character, a place or a thing.
     */
    fun stripPossessive(raw: String): String =
        raw.split(POSSESSIVE_INNER).last().replace(POSSESSIVE_TRAILING, "").trim()

    /** Contraction tails. `'s` is excluded on purpose: that one is the possessive, stripped above. */
    private val CONTRACTION_TAIL = Regex("""(?i)n['’]t$|['’](m|ll|d|ve|re)$""")

    private val POSSESSIVE_INNER = Regex("""['’]s\s+""")
    private val POSSESSIVE_TRAILING = Regex("""['’]s?$""")

    /**
     * What [name] denotes, from its head word and how often it has spoken.
     *
     * A head noun decides first: `Zhou Family` is a faction, `Qiyun Realm` a place, and neither
     * becomes a character however many lines a bad attribution hands it. A title, or speaking in
     * two separate chapters, is what makes a bare name a person.
     */
    fun classifyKind(name: String, speakingChapters: Int): NameKind {
        val parts = name.trim().split(WHITESPACE).filter { it.isNotBlank() }
        if (parts.isEmpty()) return NameKind.UNKNOWN
        val head = parts.last().lowercase(Locale.ROOT).trimEnd('.')
        if (head in SpeakerLexicon.FACTION_HEADS) return NameKind.FACTION
        if (head in SpeakerLexicon.PLACE_HEADS) return NameKind.PLACE
        if (parts.size > 1 && parts.any {
                it.lowercase(Locale.ROOT).trimEnd('.') in SpeakerLexicon.SINGLE_WORD_HONORIFICS
            }
        ) {
            return NameKind.PERSON
        }
        if (speakingChapters >= 2) return NameKind.PERSON
        return NameKind.UNKNOWN
    }

    /**
     * True when the head of [name] is a word this book also writes in lowercase.
     *
     * This is the book teaching its own grammar: `Divine Sense` is a common noun wearing capitals
     * because the same book writes `his divine sense` — while `Chen Yuan` survives, because `yuan`
     * is never lowercase here. No word list, so it carries to the next book unchanged.
     */
    fun headIsCommonWord(name: String, commonWords: Set<String>): Boolean {
        if (commonWords.isEmpty()) return false
        val stripped = stripLeadingHonorific(name)
        val head = stripped.split(WHITESPACE).lastOrNull()?.lowercase(Locale.ROOT)?.trimEnd('.')
            ?: return false
        return head.isNotEmpty() && head in commonWords
    }

    /** True when any part of [name] is a title: `Elder Xu`, `Professor Morris`, `Celestial Venerable Huanxi`. */
    fun hasTitleToken(name: String): Boolean =
        name.trim().split(WHITESPACE).any {
            it.lowercase(Locale.ROOT).trimEnd('.') in SpeakerLexicon.SINGLE_WORD_HONORIFICS
        }

    /**
     * True when [name] sits directly beside a speech verb: `said Lin`, `Lin said`, `asked Lin`.
     *
     * The one syntactic signal that separates a speaker from a thing. `Divine Sense` is never
     * `"…," said Divine Sense`; a person is, constantly.
     */
    fun isSpeechAdjacent(text: String, name: String): Boolean {
        if (name.isBlank()) return false
        var from = 0
        while (true) {
            val idx = text.indexOf(name, from)
            if (idx < 0) return false
            val before = text.substring(0, idx)
            val after = text.substring((idx + name.length).coerceAtMost(text.length))
            // Three words either side, not one: "Eun Haje-ssi said" and "said the young Xu Haoming"
            // both put a word between the name and its verb, and reading only the adjacent token
            // made every honorific-suffixed name look like it never speaks.
            val beforeWords = WORD.findAll(before).toList()
                .takeLast(3)
                .map { it.value.lowercase(Locale.ROOT) }
            val afterWords = WORD.findAll(after).take(3)
                .map { it.value.lowercase(Locale.ROOT) }
                .toList()
            if (beforeWords.any { it in SpeakerLexicon.SPEECH_VERB_SET } ||
                afterWords.any { it in SpeakerLexicon.SPEECH_VERB_SET }
            ) {
                return true
            }
            from = idx + 1
        }
    }

    private val WORD = Regex("""[\p{L}']+""")

    /** True when the character before [index] opens dialogue: a quote mark or a dash. */
    fun followsDialogueMark(text: String, index: Int): Boolean {
        var i = index - 1
        while (i >= 0 && text[i].isWhitespace()) i--
        if (i < 0) return false
        return text[i] in "\"'\u201C\u201D\u2018\u2019\u2014\u2013\u00AB\u00BB"
    }

    /** `Elder Lin` -> `Lin`, `Senior Sister Mei` -> `Mei`, `Lin Feng` -> `Lin Feng`. */
    fun stripLeadingHonorific(name: String): String {
        val tokens = name.trim().split(WHITESPACE)
        if (tokens.size <= 1) return name.trim()
        if (tokens.size >= 3) {
            val twoWord = "${tokens[0]} ${tokens[1]}".lowercase(Locale.ROOT).trimEnd('.')
            if (twoWord in SpeakerLexicon.TWO_WORD_HONORIFICS) {
                return tokens.drop(2).joinToString(" ")
            }
        }
        val oneWord = tokens[0].lowercase(Locale.ROOT).trimEnd('.')
        if (oneWord in SpeakerLexicon.SINGLE_WORD_HONORIFICS && tokens.size >= 2) {
            return tokens.drop(1).joinToString(" ")
        }
        return name.trim()
    }

    /** `Senior Sister Mei` -> `Senior Sister`, `Elder Chen` -> `Elder`, `Mei` -> null. */
    fun extractLeadingHonorific(name: String): String? {
        val tokens = name.trim().split(WHITESPACE)
        if (tokens.size <= 1) return null
        if (tokens.size >= 3) {
            val twoWord = "${tokens[0]} ${tokens[1]}".lowercase(Locale.ROOT).trimEnd('.')
            if (twoWord in SpeakerLexicon.TWO_WORD_HONORIFICS) return "${tokens[0]} ${tokens[1]}"
        }
        val oneWord = tokens[0].lowercase(Locale.ROOT).trimEnd('.')
        if (oneWord in SpeakerLexicon.SINGLE_WORD_HONORIFICS && tokens.size >= 2) return tokens[0]
        return null
    }

    /**
     * The given name used for the lexicon and morphology priors.
     *
     * For two-word names starting with a common Chinese surname (e.g. `Lin Qingyi`), returns the
     * second token rather than the surname so surnames never bias gender.
     */
    fun extractGivenNameToken(name: String): String {
        val stripped = stripLeadingHonorific(name)
        val tokens = stripped.split(WHITESPACE).filter { it.isNotBlank() }
        if (tokens.isEmpty()) return ""
        val firstLower = tokens.first().lowercase(Locale.ROOT).trimEnd('.')
        if (tokens.size >= 2 && firstLower in SpeakerLexicon.CHINESE_SURNAMES) {
            return tokens[1]
        }
        return tokens.first()
    }

    /** True when [name] is a bare unnamed role label like `Imperial Guard` or `Old Beggar`. */
    fun isGenericRoleName(name: String): Boolean {
        val normalized = name.trim().lowercase(Locale.ROOT).replace(WHITESPACE, " ")
        if (normalized in SpeakerLexicon.GENERIC_ROLE_NAMES) return true
        val tokens = normalized.split(' ').filter { it.isNotBlank() }
        if (tokens.isEmpty()) return true
        // Single-word honorific/role without a proper name
        if (tokens.size == 1 && (tokens[0] in SpeakerLexicon.HONORIFIC_ONLY_WORDS || tokens[0] in SpeakerLexicon.GENERIC_ROLE_NAMES)) {
            return true
        }
        return false
    }

    /** True when [name] is purely `<Title> <Surname>` (e.g. `General Shen`, `Brother Bai`, `Emperor Ji`). */
    fun isTitlePlusSingleToken(name: String): Boolean {
        val honorific = extractLeadingHonorific(name) ?: return false
        val stripped = stripLeadingHonorific(name)
        val tokens = stripped.split(WHITESPACE).filter { it.isNotBlank() }
        return honorific.isNotBlank() && tokens.size == 1
    }

    /** Whole-word, case-insensitive containment. `sister` must not match `stepsister`. */
    fun containsWholeTerm(haystackLower: String, termLower: String): Boolean {
        if (termLower.isEmpty() || haystackLower.isEmpty()) return false
        var from = 0
        while (true) {
            val idx = haystackLower.indexOf(termLower, from)
            if (idx < 0) return false
            val before = if (idx == 0) null else haystackLower[idx - 1]
            val afterIndex = idx + termLower.length
            val after = if (afterIndex >= haystackLower.length) null else haystackLower[afterIndex]
            val beforeOk = before == null || !before.isLetter()
            val afterOk = after == null || !after.isLetter()
            if (beforeOk && afterOk) return true
            from = idx + 1
        }
    }

    private val NON_WORD = Regex("[^a-z']+")

    /** Splits a lowercase span into word tokens, for set membership checks. */
    fun words(spanLower: String): List<String> =
        spanLower.split(NON_WORD).filter { it.isNotEmpty() }

    /** True when [index] is the first non-space character of the text or follows a sentence end. */
    fun startsSentence(text: String, index: Int): Boolean {
        var i = index - 1
        while (i >= 0 && text[i].isWhitespace()) i--
        if (i < 0) return true
        return text[i] in ".!?\u2026" || text[i] == '\n'
    }

    /** `Elena` and `elena` are the same character; so are `Dr. Chen` and `Dr Chen`. */
    fun key(name: String): String = foldForNames(name).trim().lowercase(Locale.ROOT).replace(WHITESPACE, " ")

    // ---------------------------------------------------------------------------------------
    // Text folding: one name must not become two
    // ---------------------------------------------------------------------------------------

    /**
     * Folds the characters that split one name in two before any name is read.
     *
     * Three kinds, all of them present in real books: zero-width characters (U+200B, U+200C,
     * U+200D, U+2060, U+FEFF, and the soft hyphen) sitting inside a word and breaking the token;
     * the non-breaking hyphen (U+2011) and its relatives, which are not the ASCII hyphen the name
     * pattern expects, so `Ji-won` and `Ji‑won` are two different characters; and Cyrillic or
     * Greek letters that look like Latin ones in a copy that swapped them.
     *
     * Homoglyphs are folded only inside a token that already holds a Latin letter, so a genuinely
     * Cyrillic or Greek name is left exactly as the book wrote it. En and em dashes are left
     * alone: they mark dialogue, and folding them would change how quotes are read.
     */
    fun foldForNames(text: String): String {
        if (text.isEmpty()) return text
        var needsFolding = false
        for (ch in text) {
            if (ch in FOLD_AWAY || ch in HYPHEN_VARIANTS) {
                needsFolding = true
                break
            }
        }
        if (!needsFolding && text.none { it in HOMOGLYPHS }) return text

        val stripped = StringBuilder(text.length)
        for (ch in text) {
            when (ch) {
                in FOLD_AWAY -> Unit
                in HYPHEN_VARIANTS -> stripped.append('-')
                else -> stripped.append(ch)
            }
        }
        if (stripped.none { it in HOMOGLYPHS }) return stripped.toString()

        val out = StringBuilder(stripped.length)
        var i = 0
        while (i < stripped.length) {
            val ch = stripped[i]
            if (ch.isLetter()) {
                var end = i
                while (end < stripped.length && stripped[end].isLetter()) end++
                val token = stripped.substring(i, end)
                out.append(if (token.any { it.isLatinLetter() }) foldHomoglyphs(token) else token)
                i = end
            } else {
                out.append(ch)
                i++
            }
        }
        return out.toString()
    }

    private fun foldHomoglyphs(token: String): String {
        if (token.none { it in HOMOGLYPHS }) return token
        val out = StringBuilder(token.length)
        for (ch in token) out.append(HOMOGLYPHS[ch] ?: ch)
        return out.toString()
    }

    private fun Char.isLatinLetter(): Boolean = this in 'a'..'z' || this in 'A'..'Z'

    private val FOLD_AWAY: Set<Char> = setOf(
        '\u200B', '\u200C', '\u200D', '\u2060', '\uFEFF', '\u00AD'
    )

    /** Hyphen variants that are a hyphen inside a name. En and em dashes are punctuation here. */
    private val HYPHEN_VARIANTS: Set<Char> = setOf('\u2010', '\u2011', '\u2012')

    /** Cyrillic and Greek letters that render as Latin ones, and the Latin letter each stands for. */
    private val HOMOGLYPHS: Map<Char, Char> = mapOf(
        // Cyrillic capitals
        '\u0410' to 'A', '\u0412' to 'B', '\u0415' to 'E', '\u041A' to 'K', '\u041C' to 'M',
        '\u041D' to 'H', '\u041E' to 'O', '\u0420' to 'P', '\u0421' to 'C', '\u0422' to 'T',
        '\u0423' to 'Y', '\u0425' to 'X', '\u0405' to 'S', '\u0406' to 'I', '\u0408' to 'J',
        // Cyrillic lowercase
        '\u0430' to 'a', '\u0435' to 'e', '\u043E' to 'o', '\u0440' to 'p', '\u0441' to 'c',
        '\u0443' to 'y', '\u0445' to 'x', '\u0456' to 'i', '\u0455' to 's', '\u0501' to 'd',
        '\u04BB' to 'h', '\u04CF' to 'l', '\u0458' to 'j', '\u051B' to 'q', '\u051D' to 'w',
        // Greek
        '\u0391' to 'A', '\u0392' to 'B', '\u0395' to 'E', '\u0396' to 'Z', '\u0397' to 'H',
        '\u0399' to 'I', '\u039A' to 'K', '\u039C' to 'M', '\u039D' to 'N', '\u039F' to 'O',
        '\u03A1' to 'P', '\u03A4' to 'T', '\u03A5' to 'Y', '\u03A7' to 'X',
        '\u03B1' to 'a', '\u03B5' to 'e', '\u03B9' to 'i', '\u03BA' to 'k', '\u03BD' to 'v',
        '\u03BF' to 'o', '\u03C1' to 'p', '\u03C5' to 'u', '\u03C7' to 'x'
    )

    // ---------------------------------------------------------------------------------------
    // How a name is used in its sentence: as a person, or as the object of a preposition
    // ---------------------------------------------------------------------------------------

    /**
     * Counts how [name] is used in [text]: after a preposition (`in Japan`), or standing on its
     * own (`Japan's ports`, `Japan is large`).
     *
     * A place is named almost only as the object of a preposition; a person is not. This is the
     * noun test the review asked for — a count of uses, not a gazetteer of place names, so it
     * carries to the next book unchanged.
     */
    fun countUses(text: String, name: String): NameUses {
        if (name.isBlank() || text.isEmpty()) return NameUses()
        val words = wordSpans(text)
        var prepositional = 0
        var bare = 0
        var verbAdjacent = 0
        var possessor = 0
        var addressed = 0
        var from = 0
        while (true) {
            val idx = text.indexOf(name, from, ignoreCase = true)
            if (idx < 0) break
            val end = idx + name.length
            val before = wordEndingBefore(text, words, idx)?.lowercase(Locale.ROOT)
            val afterSpan = words.firstOrNull { it.first >= end }
            val after = afterSpan?.let { text.substring(it).lowercase(Locale.ROOT) }

            if (before != null && before in SpeakerLexicon.PREPOSITIONS) prepositional++ else bare++
            // A person is the subject or object of a verb; `Tiger's Roar` is neither.
            if ((before != null && before in SpeakerLexicon.PERSON_VERB_SET) ||
                (after != null && after in SpeakerLexicon.PERSON_VERB_SET)
            ) {
                verbAdjacent++
            }
            // `Xiao Doubao's mother`: the name owns something, which a name does and a noun
            // inside a compound (`Tiger's Roar`) does not.
            if (text.startsWith("'s", end) || text.startsWith("\u2019s", end)) possessor++
            // `Stand aside, Elena.` Somebody is being spoken to, which only a person is. A lone
            // `Roar!` is an interjection: it has no comma in front of it and is never addressed.
            if (isAddressedAt(text, idx, end)) addressed++
            from = end
        }
        return NameUses(
            prepositional = prepositional,
            bare = bare,
            verbAdjacent = verbAdjacent,
            possessor = possessor,
            addressed = addressed
        )
    }

    /**
     * True when the text uses [name] as a person at least once: doing a verb, owning something,
     * or carrying a title.
     *
     * The one question a cast cannot answer by counting: `Chinese medicine`, `Buddhist concept`
     * and `Tiger's Roar` are named constantly and never do anything. A name that fails this is
     * not voiced on the strength of a decoder guess alone — it is offered for review instead,
     * where one tap adds it.
     */
    fun isUsedAsAPerson(uses: NameUses, name: String): Boolean =
        uses.verbAdjacent > 0 || uses.possessor > 0 || uses.addressed > 0 || hasTitleToken(name)

    /** True when somebody addresses [name] in [text]: `Stand aside, Elena.` */
    fun isAddressedIn(text: String, name: String): Boolean {
        if (name.isBlank() || text.isEmpty()) return false
        var from = 0
        while (true) {
            val idx = text.indexOf(name, from, ignoreCase = true)
            if (idx < 0) return false
            if (isAddressedAt(text, idx, idx + name.length)) return true
            from = idx + name.length
        }
    }

    /**
     * `, Elena.` or `Elena, listen` — the two ways a book addresses somebody.
     *
     * A comma on the inside edge and a sentence end (or a lowercase word) on the other. That is
     * enough to tell `Cripple, you've come again?` from `Japan, Kyoto, and Osaka` (the next word
     * is a name, not a sentence) and from `Huh?` (no comma at all).
     */
    private fun isAddressedAt(text: String, start: Int, end: Int): Boolean {
        var after = end
        while (after < text.length && text[after] == ' ') after++
        val commaAfter = after < text.length && text[after] == ','
        if (commaAfter) {
            var k = after + 1
            while (k < text.length && text[k] == ' ') k++
            if (k < text.length && (text[k].isLowerCase() || text[k] == '\u201C')) return true
        }
        var before = start - 1
        while (before >= 0 && text[before] == ' ') before--
        if (before < 0 || text[before] != ',') return false
        return after < text.length && text[after] in ".!?\u2026\"\u201D"
    }

    /**
     * True when [name] is the subject or the object of a speech verb: `Japan said`, `said Japan`.
     *
     * Stricter than [isSpeechAdjacent] on purpose. That one reads three words either side, which
     * is right for deciding whether a name is a speaker and wrong for deciding whether a thing is
     * one: in `"We leave for Japan tomorrow," Kenji said`, the verb belongs to Kenji, three words
     * past Japan, and adjacency counted it as Japan speaking.
     */
    fun isSpeechSubject(text: String, name: String): Boolean {
        if (name.isBlank() || text.isEmpty()) return false
        val words = wordSpans(text)
        var from = 0
        while (true) {
            val idx = text.indexOf(name, from)
            if (idx < 0) return false
            val end = (idx + name.length).coerceAtMost(text.length)
            val before = words.lastOrNull { it.last < idx }
            val after = words.firstOrNull { it.first >= end }
            val afterNext = after?.let { first -> words.firstOrNull { it.first >= first.last + 1 } }
            val beforePrevious = before?.let { last -> words.lastOrNull { it.last < last.first } }

            val verbAfter = after?.let { text.substring(it).lowercase(Locale.ROOT) }
                ?.let { it in SpeakerLexicon.SPEECH_VERB_SET } == true ||
                (after != null && afterNext != null &&
                    text.substring(after).lowercase(Locale.ROOT).endsWith("ly") &&
                    text.substring(afterNext).lowercase(Locale.ROOT) in SpeakerLexicon.SPEECH_VERB_SET)
            val verbBefore = before?.let { text.substring(it).lowercase(Locale.ROOT) }
                ?.let { it in SpeakerLexicon.SPEECH_VERB_SET } == true ||
                (before != null && beforePrevious != null &&
                    text.substring(beforePrevious).lowercase(Locale.ROOT) in
                    SpeakerLexicon.SPEECH_VERB_SET &&
                    text.substring(before).lowercase(Locale.ROOT).endsWith("ly"))
            if (verbAfter || verbBefore) return true
            from = idx + 1
        }
    }

    /** The character ranges of every word in [text], in order, for the two counters above. */
    private fun wordSpans(text: String): List<IntRange> = WORD.findAll(text).map { it.range }.toList()

    /** The word that ends just before [index], if there is one. */
    private fun wordEndingBefore(text: String, words: List<IntRange>, index: Int): String? {
        val span = words.lastOrNull { it.last < index } ?: return null
        return text.substring(span)
    }

    /**
     * The singular behind a plural-looking name, or null when [name] is not plural-shaped.
     *
     * `Dang Seo-rins` -> `dang seo-rin`, `Tieflings` -> `tiefling`. Used only when the singular is
     * itself a candidate in the same book, so a name that genuinely ends in `s` is never cut.
     */
    fun pluralStem(name: String): String? {
        val lower = name.trim().lowercase(Locale.ROOT)
        if (lower.length < 4 || !lower.endsWith("s")) return null
        if (lower.endsWith("'s")) return lower.dropLast(2).takeIf { it.isNotEmpty() }
        if (lower.endsWith("ies") && lower.length > 5) return lower.dropLast(3) + "y"
        if (lower.endsWith("es") && lower.length > 5) return lower.dropLast(2)
        return lower.dropLast(1)
    }
}

/** How a name is used in a span of text: after a preposition, or standing on its own. */
internal data class NameUses(
    val prepositional: Int = 0,
    val bare: Int = 0,
    /** Times a person-verb sat immediately before or after the name. */
    val verbAdjacent: Int = 0,
    /** Times the name owned something: `Xiao Doubao's mother`. */
    val possessor: Int = 0,
    /** Times somebody addressed the name: `Stand aside, Elena.` */
    val addressed: Int = 0
) {
    val total: Int get() = prepositional + bare

    /** True when the name is used mostly as the object of a preposition. */
    val mostlyPrepositional: Boolean
        get() = prepositional >= MIN_PREPOSITIONAL_USES && prepositional > bare

    private companion object {
        /** One prepositional use is a coincidence; two is how the book writes this word. */
        const val MIN_PREPOSITIONAL_USES = 2
    }
}
