package com.example.attribution

import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.ln

/**
 * Builds and holds the per-chapter evidence table: which names occur, how often, what titles they
 * carry, and how strongly gendered pronouns co-occur with them.
 *
 * Pronoun evidence is distance-weighted, not counted. A `she` three characters after "Elena" says
 * far more than one 150 characters away, and summing `1/d` (spec §5.1) keeps that ordering while
 * still letting a large number of distant pronouns accumulate into real evidence.
 *
 * Pronouns inside quotation marks are ignored throughout: a character can say "she" about somebody
 * else, and that must never colour their own gender.
 */
/**
 * Confidence carried by a review-only suggestion. Low on purpose: it is a phrase the engine has
 * already decided is not a person, and the review list shows it so the reader can say otherwise.
 */
private const val REVIEW_ONLY_CONFIDENCE = 0.2f

internal class CharacterEvidenceCollector {

    private val evidence = linkedMapOf<String, CharacterEvidence>()

    /** Tracks `(paragraphIndex, characterKey)` pairs whose pronouns were already scored. */
    private val scoredParagraphKeys = HashSet<String>()

    /** Names the reader has told this book to forget; they are never registered again. */
    private val ignored = linkedSetOf<String>()

    /**
     * Name-shaped phrases that are not people — "Chaos Gate", "Zhou Family".
     *
     * Kept out of [evidence] on purpose: nothing here can be given a line, a gender or a voice.
     * They exist only to be offered to the reader for review, so a place name the book keeps
     * repeating can be dismissed once instead of vanishing without a trace.
     */
    private val reviewOnly = linkedMapOf<String, CastCandidate>()

    fun evidenceMap(): Map<String, CharacterEvidence> = evidence

    /** Phrases offered for review and never voiced, one entry per name. */
    fun reviewOnlyCandidates(): List<CastCandidate> = reviewOnly.values.toList()

    /** Drops [names] and refuses to re-register them for the rest of the analysis. */
    fun ignoreNames(names: Collection<String>) {
        names.forEach { raw ->
            // A review-only name ("Chaos Gate") is not a candidate name, so it has to be read the
            // second way as well, or "ignore this" would leave it in the review list for ever.
            val clean = NameLexicon.normalizeCandidateName(raw)
                ?: NameLexicon.reviewOnlyCandidateName(raw)
                ?: return@forEach
            ignored.add(NameLexicon.key(clean))
            evidence.remove(NameLexicon.key(clean))
            reviewOnly.remove(NameLexicon.key(clean))
        }
    }

    fun isIgnored(name: String): Boolean = NameLexicon.key(name) in ignored

    fun evidenceFor(name: String): CharacterEvidence? = evidence[NameLexicon.key(name)]

    /**
     * Seeds the table from the persisted cross-chapter cast so a character keeps the gender the
     * previous chapter established, and so their aliases survive.
     *
     * The saved mention count is deliberately **not** carried in. It used to be added here, and
     * then the chapter's own mentions were added on top and the sum written back, so a character
     * re-analysed once per chapter grew by one chapter's worth each time: a book with 1,117
     * occurrences of a name stored 3,639 mentions for it. A count has to mean occurrences, so the
     * only count this chapter reports is the one it counted.
     */
    fun seedFromExistingCast(profiles: List<CharacterProfile>) {
        for (profile in profiles) {
            val clean = NameLexicon.normalizeCandidateName(profile.canonicalName) ?: continue
            if (clean.equals(CharacterVoiceCatalogNames.NARRATOR, ignoreCase = true)) continue
            val ev = evidence.getOrPut(NameLexicon.key(clean)) {
                CharacterEvidence(rawName = clean, canonicalName = clean)
            }
            ev.seededAsPerson = true
            profile.aliases.forEach { alias ->
                NameLexicon.normalizeCandidateName(alias)?.let { ev.aliases.add(it) }
            }
            NameLexicon.extractLeadingHonorific(clean)?.let { ev.detectedTitles.add(it) }
        }
    }

    /**
     * Makes sure [rawName] exists in the table without counting another mention. Used for names
     * the decoder or a sieve resolved from context, so they still reach the chapter's cast.
     */
    fun ensureKnown(rawName: String) {
        val clean = NameLexicon.normalizeCandidateName(rawName) ?: return
        evidence.getOrPut(NameLexicon.key(clean)) {
            CharacterEvidence(rawName = clean, canonicalName = clean)
        }
    }

    /** Seeds the optional first-person protagonist, who is spoken about but never named. */
    fun seedFirstPerson(name: String?, gender: Gender) {
        val clean = NameLexicon.normalizeCandidateName(name) ?: return
        val ev = evidence.getOrPut(NameLexicon.key(clean)) {
            CharacterEvidence(rawName = clean, canonicalName = clean)
        }
        ev.mentionCount = (ev.mentionCount + 2).coerceAtLeast(2)
        ev.seededAsPerson = true
        when (gender) {
            Gender.MALE -> {
                ev.malePronounWeight += 4.0
                ev.malePronounHits += 4
            }
            Gender.FEMALE -> {
                ev.femalePronounWeight += 4.0
                ev.femalePronounHits += 4
            }
            else -> Unit
        }
    }

    /**
     * Records one mention of [rawName] and scans [contextText] (a paragraph, or the paragraph the
     * mention sits in) for gendered pronouns that belong to it.
     *
     * Pronoun accumulation runs **once per `(paragraphIndex, character)`** so a character named
     * three times in one paragraph never multiplies the same pronoun's weight by three.
     *
     * @return the canonical spelling stored for this character
     */
    fun registerName(
        rawName: String,
        contextText: String,
        allNamesInParagraph: List<String> = emptyList(),
        paragraphIndex: Int = -1
    ): String {
        val clean = NameLexicon.normalizeCandidateName(rawName) ?: return rawName.trim()
        val key = NameLexicon.key(clean)
        if (key in ignored) return clean
        val ev = evidence.getOrPut(key) { CharacterEvidence(rawName = clean, canonicalName = clean) }
        ev.mentionCount++
        recordUse(ev, clean, contextText, allNamesInParagraph, paragraphIndex)
        // How the book uses this word, counted once per mention: `in Japan` or `Japan's ports`.
        val uses = NameLexicon.countUses(contextText, clean)
        ev.prepositionalMentions += uses.prepositional
        ev.bareMentions += uses.bare
        ev.verbAdjacentHits += uses.verbAdjacent
        ev.possessorHits += uses.possessor
        ev.addressedHits += uses.addressed
        if (NameLexicon.isSpeechSubject(contextText, clean)) ev.speechSubjectHits++
        return ev.canonicalName
    }

    /**
     * Records what a name does in [contextText] without counting another mention.
     *
     * Pass 1 and Pass 2 call this when they resolve a speaker from a speech tag or an action beat.
     * The mention itself was already counted when the paragraph was scanned, and the line was
     * counted again as a speaking line, so counting it here as well made one occurrence into
     * three — which is what put a 1.44× median inflation on the mention counts the cast is ranked
     * by. What is genuinely new at this point is the evidence: the speech tag, the title, the
     * pronouns around it.
     */
    fun recordSpeechEvidence(
        rawName: String,
        contextText: String,
        allNamesInParagraph: List<String> = emptyList(),
        paragraphIndex: Int = -1
    ): String {
        val clean = NameLexicon.normalizeCandidateName(rawName) ?: return rawName.trim()
        val key = NameLexicon.key(clean)
        if (key in ignored) return clean
        val ev = evidence.getOrPut(key) { CharacterEvidence(rawName = clean, canonicalName = clean) }
        recordUse(ev, clean, contextText, allNamesInParagraph, paragraphIndex)
        return ev.canonicalName
    }

    private fun recordEvidenceSnippet(ev: CharacterEvidence, snippet: String, preferFront: Boolean) {
        val trimmed = snippet.trim().take(MAX_SNIPPET_CHARS)
        if (trimmed.length < 8) return
        if (ev.evidenceSnippets.any { it.equals(trimmed, ignoreCase = true) }) return
        if (ev.evidenceSnippets.size < MAX_SNIPPETS_PER_CHARACTER) {
            if (preferFront) ev.evidenceSnippets.add(0, trimmed) else ev.evidenceSnippets.add(trimmed)
        } else if (preferFront) {
            ev.evidenceSnippets.removeAt(ev.evidenceSnippets.lastIndex)
            ev.evidenceSnippets.add(0, trimmed)
        }
    }

    /** Everything a sighting of [clean] in [contextText] proves, except that it is a mention. */
    private fun recordUse(
        ev: CharacterEvidence,
        clean: String,
        contextText: String,
        allNamesInParagraph: List<String>,
        paragraphIndex: Int
    ) {
        val key = NameLexicon.key(clean)
        val speechAdj = NameLexicon.isSpeechAdjacent(contextText, clean)
        if (speechAdj) ev.speechTagHits++
        NameLexicon.extractLeadingHonorific(clean)?.let { ev.detectedTitles.add(it) }
        val snippet = sentenceContaining(contextText, clean)
        if (ev.firstMentionLine.isBlank() && snippet.isNotBlank()) {
            ev.firstMentionLine = snippet
            ev.firstParagraphIndex = paragraphIndex
        }
        if (snippet.isNotBlank()) recordEvidenceSnippet(ev, snippet, preferFront = speechAdj)
        if (paragraphIndex < 0 || scoredParagraphKeys.add("$paragraphIndex:$key")) {
            accumulatePronounEvidence(ev, key, contextText, allNamesInParagraph)
        }
    }

    /**
     * Records that a character was addressed inside a line of dialogue: `Stand aside, Elena.`
     *
     * Elena may be named nowhere in the narration and still be the person the decoder hands the
     * next line to. Being spoken to is proof of a person in a way that being mentioned is not —
     * but only the comma form counts, because `Roar!` is an interjection wearing a capital.
     */
    fun recordAddressed(rawName: String, quoteText: String) {
        val clean = NameLexicon.normalizeCandidateName(rawName) ?: return
        if (NameLexicon.key(clean) in ignored) return
        if (!NameLexicon.isAddressedIn(quoteText, clean)) return
        val ev = evidence.getOrPut(NameLexicon.key(clean)) {
            CharacterEvidence(rawName = clean, canonicalName = clean)
        }
        ev.addressedHits++
    }

    /** Names mentioned in a paragraph of narration, in reading order, with their character offsets. */
    fun scanParagraph(paragraphText: String): List<Pair<String, Int>> {
        val (strong, weak) = scanParagraphEvidence(paragraphText)
        return (strong + weak).sortedBy { it.second }
    }

    /**
     * The same scan, split by how much the capital proves.
     *
     * A capital **mid-sentence** is strong evidence of a name. A capital that opens a sentence, a
     * line of dialogue or a dash-led turn is weak: every English sentence starts with one, and
     * German, Italian and Russian dialogue capitalize or dash there too. Weak evidence only counts
     * when the same name also has strong evidence somewhere in the chapter, which is why "Suddenly"
     * never survives while "Xiulan looked…" does.
     */
    fun scanParagraphEvidence(
        paragraphText: String
    ): Pair<List<Pair<String, Int>>, List<Pair<String, Int>>> {
        val narrative = DialogueText.stripQuotedSpans(paragraphText)
        if (narrative.isBlank()) return emptyList<Pair<String, Int>>() to emptyList()
        val strong = mutableListOf<Pair<String, Int>>()
        val weak = mutableListOf<Pair<String, Int>>()
        for (m in SpeakerLexicon.CANDIDATE_PROPER_NAME_REGEX.findAll(narrative)) {
            val clean = NameLexicon.normalizeCandidateName(m.groupValues[1])
            if (clean == null) {
                // Name-shaped but a thing rather than a person: offered for review, never voiced.
                NameLexicon.reviewOnlyCandidateName(m.groupValues[1])
                    ?.let { offerForReview(it, narrative) }
                continue
            }
            val opensSentence = NameLexicon.startsSentence(narrative, m.range.first) ||
                NameLexicon.followsDialogueMark(narrative, m.range.first)
            // A capital at the start of a sentence is weak evidence on its own — "The road was
            // long" — but a capitalised word that is the *subject* of the sentence is a name:
            // "Marcus grabbed her arm", "Elena stepped forward". Those names appear nowhere else,
            // so calling them weak dropped them from the cast entirely and left the decoder with
            // one speaker to choose from, which is why every untagged line went to the wrong
            // person. Weak now means "sentence-initial and not followed by a predicate".
            val subjectOfSentence = opensSentence &&
                followedByLowercaseWord(narrative, m.range.last + 1)
            if (opensSentence && !subjectOfSentence) {
                weak.add(clean to m.range.first)
            } else {
                strong.add(clean to m.range.first)
            }
        }
        return strong to weak
    }

    /**
     * Records one sighting of a phrase that is a thing, not a person.
     *
     * Deliberately separate from [evidence]: the review list is a list of suggestions, and a
     * suggestion must not be able to earn a line of dialogue, a gender or a voice.
     */
    private fun offerForReview(name: String, triggerLine: String) {
        if (isIgnored(name)) return
        val key = NameLexicon.key(name)
        val existing = reviewOnly[key]
        reviewOnly[key] = if (existing == null) {
            CastCandidate(
                canonicalName = name,
                confidence = REVIEW_ONLY_CONFIDENCE,
                mentionCount = 1,
                triggerLine = triggerLine.trim()
            )
        } else {
            existing.copy(mentionCount = existing.mentionCount + 1)
        }
    }

    /**
     * True when the next word after [from] is lowercase, i.e. the phrase before it is the subject
     * of a predicate rather than a capitalised phrase continuing in capitals ("The White Talent")
     * or ending in punctuation.
     */
    private fun followedByLowercaseWord(text: String, from: Int): Boolean {
        var i = from
        while (i < text.length && text[i] == ' ') i++
        return i < text.length && text[i].isLowerCase()
    }

    fun extractCandidateNamesFromNarrative(narrativeText: String): List<String> =
        scanParagraph(narrativeText).map { it.first }

    /**
     * Sums `1/d` for every gendered pronoun whose nearest sentence-scoped character antecedent is
     * this one.
     *
     * Key accuracy fixes over the earlier raw-substring window:
     *  1. Peer mentions are matched on **whole-word boundaries** so short names never hit inside
     *     ordinary words (`"li"` inside `"smiling"`, `"he"` inside `"shen"`).
     *  2. Pronouns bind primarily to mentions inside the **same sentence**; only a bare pronoun
     *     near the start of a sentence may fall back to the immediately preceding sentence (with
     *     attenuated weight).
     *  3. Pronouns inside quotes were already stripped.
     */
    private fun accumulatePronounEvidence(
        ev: CharacterEvidence,
        key: String,
        contextText: String,
        allNamesInParagraph: List<String>
    ) {
        val narrative = DialogueText.stripQuotedSpans(contextText).lowercase(Locale.ROOT)
        if (narrative.isBlank()) return

        val peerNames = (allNamesInParagraph + ev.rawName)
            .mapNotNull { NameLexicon.normalizeCandidateName(it)?.lowercase(Locale.ROOT) }
            .distinct()
        if (peerNames.isEmpty()) return

        // Whole-word peer mention offsets so short names never match substrings of other words.
        val occurrences = mutableListOf<PeerOccurrence>()
        for (peer in peerNames) {
            var from = 0
            while (true) {
                val idx = narrative.indexOf(peer, from)
                if (idx < 0) break
                val beforeOk = idx == 0 || !narrative[idx - 1].isLetterOrDigit()
                val afterIdx = idx + peer.length
                val afterOk = afterIdx >= narrative.length || !narrative[afterIdx].isLetterOrDigit()
                if (beforeOk && afterOk) {
                    occurrences.add(PeerOccurrence(peer, idx, afterIdx))
                }
                from = idx + 1
            }
        }
        if (occurrences.isEmpty()) return

        // Sentence boundaries (half-open ranges inside `narrative`).
        val sentenceRanges = splitSentenceRanges(narrative)
        fun sentenceIndexOf(offset: Int): Int {
            for (i in sentenceRanges.indices) {
                val r = sentenceRanges[i]
                if (offset in r.first until r.second) return i
            }
            return sentenceRanges.lastIndex.coerceAtLeast(0)
        }

        // Word-token starts for distance weighting.
        val tokenStarts = ArrayList<Int>()
        var cursor = 0
        while (cursor < narrative.length) {
            val ch = narrative[cursor]
            if (ch.isLetterOrDigit() || ch == '\'') {
                tokenStarts.add(cursor)
                while (cursor < narrative.length &&
                    (narrative[cursor].isLetterOrDigit() || narrative[cursor] == '\'')
                ) {
                    cursor++
                }
            } else {
                cursor++
            }
        }
        fun tokenIndexAt(offset: Int): Int {
            if (tokenStarts.isEmpty()) return 0
            var low = 0
            var high = tokenStarts.size - 1
            var answer = 0
            while (low <= high) {
                val mid = (low + high) / 2
                if (tokenStarts[mid] <= offset) {
                    answer = mid
                    low = mid + 1
                } else {
                    high = mid - 1
                }
            }
            return answer
        }

        fun belongsToThisCharacter(pronounPos: Int, pronounLength: Int): Double {
            val sentIdx = sentenceIndexOf(pronounPos)
            val sentRange = sentenceRanges.getOrNull(sentIdx) ?: (0 to narrative.length)
            val sentStart = sentRange.first
            val sameSent = occurrences.filter { it.start in sentStart until sentRange.second }

            val winner: PeerOccurrence
            val attenuation: Double

            if (sameSent.isNotEmpty()) {
                val preceding = sameSent.filter { it.start < pronounPos }
                if (preceding.isNotEmpty()) {
                    winner = preceding.maxBy { it.start }
                    attenuation = 1.0
                } else {
                    // Cataphora (`"Before she left, Elena..."`) — real but weaker.
                    winner = sameSent.minBy { abs(it.start - pronounPos) }
                    attenuation = 0.5
                }
            } else {
                // Only allow cross-sentence binding from the immediately preceding sentence when
                // the pronoun appears near the opening of the current sentence.
                val wordsFromSentStart = tokenIndexAt(pronounPos) - tokenIndexAt(sentStart)
                if (sentIdx == 0 || wordsFromSentStart > 8) return 0.0
                val prevRange = sentenceRanges[sentIdx - 1]
                val prevSent = occurrences.filter { it.start in prevRange.first until prevRange.second }
                if (prevSent.isEmpty()) return 0.0
                winner = prevSent.maxBy { it.start }
                val gap = pronounPos - winner.end
                if (gap > CROSS_SENTENCE_WINDOW_CHARS) return 0.0
                attenuation = 0.65
            }

            if (winner.name != key) return 0.0
            val charDistance = if (pronounPos >= winner.start) {
                (pronounPos - winner.end).coerceAtLeast(0)
            } else {
                (winner.start - (pronounPos + pronounLength)).coerceAtLeast(0)
            }
            if (charDistance > WINDOW_CHARS) return 0.0
            val d = abs(tokenIndexAt(pronounPos) - tokenIndexAt(winner.start)).coerceAtLeast(1)
            // "Marcus grabbed her arm" is not evidence that Marcus is female.
            // Object/possessive pronouns immediately following an action verb can
            // describe someone else. Treat them as weaker than a subject pronoun.
            val pronoun = narrative.substring(pronounPos, pronounPos + pronounLength)
            val previousToken = tokenStarts.getOrNull(tokenIndexAt(pronounPos) - 1)
                ?.let { from -> narrative.substring(from).takeWhile { it.isLetterOrDigit() } }
            val objectWeight = if (pronoun in setOf("her", "him", "his", "hers") &&
                previousToken in SpeakerLexicon.PERSON_VERB_SET
            ) 0.25 else 1.0
            return objectWeight * attenuation / d.toDouble()
        }

        var male = 0.0
        for (m in SpeakerLexicon.MALE_PRONOUN_TOKEN_REGEX.findAll(narrative)) {
            male += belongsToThisCharacter(m.range.first, m.value.length)
        }
        var female = 0.0
        for (m in SpeakerLexicon.FEMALE_PRONOUN_TOKEN_REGEX.findAll(narrative)) {
            female += belongsToThisCharacter(m.range.first, m.value.length)
        }
        var neutral = 0.0
        for (m in SpeakerLexicon.NEUTRAL_PRONOUN_TOKEN_REGEX.findAll(narrative)) {
            neutral += belongsToThisCharacter(m.range.first, m.value.length)
        }

        ev.malePronounWeight += male
        ev.femalePronounWeight += female
        ev.neutralPronounWeight += neutral
        if (male > 0.0) ev.malePronounHits += 1
        if (female > 0.0) ev.femalePronounHits += 1
    }

    private data class PeerOccurrence(val name: String, val start: Int, val end: Int)

    private fun splitSentenceRanges(text: String): List<Pair<Int, Int>> {
        val out = mutableListOf<Pair<Int, Int>>()
        var start = 0
        for (i in text.indices) {
            if (text[i] in ".!?\n") {
                if (i + 1 > start) out.add(start to (i + 1))
                start = i + 1
            }
        }
        if (start < text.length) out.add(start to text.length)
        return if (out.isEmpty()) listOf(0 to text.length) else out
    }

    /** The sentence of [text] that contains [name], for candidate review and verification packs. */
    private fun sentenceContaining(text: String, name: String): String {
        val at = text.indexOf(name, ignoreCase = true)
        if (at < 0) return ""
        var start = at
        while (start > 0 && text[start - 1] !in ".!?\n") start--
        var end = at + name.length
        while (end < text.length && text[end] !in ".!?\n") end++
        if (end < text.length) end++
        return text.substring(start, end).trim().take(MAX_SNIPPET_CHARS)
    }

    private companion object {
        /** Pronouns further than this from the nearest mention are not evidence for anybody. */
        const val WINDOW_CHARS = 180
        const val CROSS_SENTENCE_WINDOW_CHARS = 160
        const val MAX_SNIPPET_CHARS = 220
        const val MAX_SNIPPETS_PER_CHARACTER = 5
    }
}

/** The narrator's canonical name, kept here so the attribution package has one source of truth. */
internal object CharacterVoiceCatalogNames {
    const val NARRATOR = "Narrator"
}

/**
 * Pass 4 and Pass 5: gender resolution and balanced alias clustering.
 *
 * Gender is a Bayesian log-odds decision over four signals, in decreasing order of trust:
 *
 *  1. **Narrative pronoun co-occurrence** (primary) — sentence-scoped, distance-weighted `Σ 1/d`.
 *  2. **Honorifics and titles** (high-confidence prior) — read from the canonical name and
 *     verified `detectedTitles` only (never from unvetted aliases, so a single bad alias cannot
 *     poison `Granny Bai` or `Lady Bai Li`).
 *  3. **Name gazetteer** (medium) — unambiguous given names only; common Chinese surnames are
 *     explicitly skipped in `NameLexicon.extractGivenNameToken`.
 *  4. **Morphology** (weak fallback) — applied only when signals 1–3 produced nothing.
 */
/**
 * One name, split into the parts the alias merge compares: the spelling, the spelling without a
 * leading title, its tokens, and how often the book mentions it.
 */
internal data class NameDecomp(
    val original: String,
    val stripped: String,
    val tokens: List<String>,
    val hasHonorific: Boolean,
    val mentionCount: Int
)

internal class BayesianGenderClassifier(
    private val honorificWeight: Double = 3.6,
    private val pronounScale: Double = 2.4,
    private val namePriorWeight: Double = 1.6,
    private val morphologyWeight: Double = 0.35,
    private val decisionThreshold: Double = 0.64
) {

    fun classifyAll(
        evidenceMap: Map<String, CharacterEvidence>,
        existingGenderMap: Map<String, Pair<Gender, Float>>,
        narrativeConfig: CastNarrativeConfig
    ): Map<String, GenderDecision> {
        val result = linkedMapOf<String, GenderDecision>()

        val fpName = NameLexicon.normalizeCandidateName(narrativeConfig.firstPersonProtagonistName)
        if (!fpName.isNullOrBlank() && narrativeConfig.firstPersonProtagonistGender != Gender.UNKNOWN &&
            narrativeConfig.firstPersonProtagonistGender != Gender.NEUTRAL
        ) {
            result[NameLexicon.key(fpName)] = GenderDecision(
                gender = narrativeConfig.firstPersonProtagonistGender,
                confidence = 0.98f,
                logOdds = if (narrativeConfig.firstPersonProtagonistGender == Gender.FEMALE) 6.0 else -6.0
            )
        }

        for ((key, ev) in evidenceMap) {
            if (key in result) continue
            result[key] = classify(ev, existingGenderMap[key])
        }
        return result
    }

    /** Scores one character. Positive log-odds means female, negative means male. */
    fun classify(ev: CharacterEvidence, prior: Pair<Gender, Float>?): GenderDecision =
        classifyFromTotals(
            canonicalName = ev.canonicalName,
            detectedTitles = ev.detectedTitles,
            femaleWeight = ev.femalePronounWeight,
            maleWeight = ev.malePronounWeight,
            neutralWeight = ev.neutralPronounWeight,
            prior = prior
        )

    /**
     * Shared Bayesian scorer reused by both per-chapter Pass 4 and whole-book [CastReconciler]
     * aggregation.
     *
     * Honorifics are read from [canonicalName] and [detectedTitles] only — never from raw aliases,
     * preventing a single colliding alias from overriding a clear title.
     */
    fun classifyFromTotals(
        canonicalName: String,
        detectedTitles: Collection<String>,
        femaleWeight: Double,
        maleWeight: Double,
        neutralWeight: Double = 0.0,
        prior: Pair<Gender, Float>? = null
    ): GenderDecision {
        var priorLogOdds = 0.0
        if (prior != null) {
            val (priorGender, priorConfidence) = prior
            val weight = priorConfidence.coerceIn(0.55f, 0.95f) * 2.2
            when (priorGender) {
                Gender.FEMALE -> priorLogOdds += weight
                Gender.MALE -> priorLogOdds -= weight
                else -> Unit
            }
        }

        val surfaceForms = (detectedTitles + canonicalName)
            .joinToString(" ")
            .lowercase(Locale.ROOT)
        var femaleTitleHits = 0
        var maleTitleHits = 0
        for (title in SpeakerLexicon.FEMALE_HONORIFICS) {
            if (NameLexicon.containsWholeTerm(surfaceForms, title)) femaleTitleHits++
        }
        for (title in SpeakerLexicon.MALE_HONORIFICS) {
            if (NameLexicon.containsWholeTerm(surfaceForms, title)) maleTitleHits++
        }
        val honorificLogOdds = honorificWeight * (femaleTitleHits.coerceAtMost(1) - maleTitleHits.coerceAtMost(1))

        val pronounTotal = femaleWeight + maleWeight + neutralWeight
        // Mild Laplace smoothing prevents single tiny hits from collapsing to 0.5 while keeping
        // tied or balanced evidence NEUTRAL and preventing extreme log-odds saturation.
        val pronounLogOdds = if (femaleWeight + maleWeight > 0.0) {
            val rawRatio = ln((0.3 + femaleWeight) / (0.3 + maleWeight))
            (pronounScale * rawRatio).coerceIn(-4.2, 4.2)
        } else {
            0.0
        }

        val givenName = NameLexicon.extractGivenNameToken(canonicalName).lowercase(Locale.ROOT)
        var namePriorLogOdds = 0.0
        var morphologyLogOdds = 0.0

        if (givenName.isNotEmpty()) {
            when {
                givenName in SpeakerLexicon.FEMALE_NAME_LEXICON -> namePriorLogOdds += namePriorWeight
                givenName in SpeakerLexicon.MALE_NAME_LEXICON -> namePriorLogOdds -= namePriorWeight
            }
        }

        // Morphology is the last resort: only when pronouns, titles and gazetteer said nothing.
        if (femaleWeight + maleWeight == 0.0 && honorificLogOdds == 0.0 && namePriorLogOdds == 0.0 &&
            givenName.length >= 3
        ) {
            morphologyLogOdds = when {
                givenName.endsWith("ia") || givenName.endsWith("elle") || givenName.endsWith("ette") ||
                    givenName.endsWith("ina") || givenName.endsWith("lyn") -> morphologyWeight
                givenName.endsWith("a") -> morphologyWeight * 0.8
                givenName.endsWith("us") || givenName.endsWith("or") || givenName.endsWith("an") ||
                    givenName.endsWith("ric") || givenName.endsWith("ton") -> -morphologyWeight
                else -> 0.0
            }
        }

        val logOdds = (priorLogOdds + honorificLogOdds + pronounLogOdds + namePriorLogOdds + morphologyLogOdds)
            .coerceIn(-4.6, 4.6)
        val pFemale = 1.0 / (1.0 + exp(-logOdds))
        val pMale = 1.0 - pFemale

        val (gender, confidence) = when {
            pFemale >= decisionThreshold -> Gender.FEMALE to pFemale
            pMale >= decisionThreshold -> Gender.MALE to pMale
            else -> Gender.NEUTRAL to maxOf(pFemale, pMale)
        }

        return GenderDecision(
            gender = gender,
            confidence = confidence.toFloat().coerceIn(0.5f, 0.98f),
            logOdds = logOdds,
            priorLogOdds = priorLogOdds,
            honorificLogOdds = honorificLogOdds,
            pronounLogOdds = pronounLogOdds,
            namePriorLogOdds = namePriorLogOdds,
            morphologyLogOdds = morphologyLogOdds,
            pronounWeightTotal = pronounTotal
        )
    }

    /** Cheap gender read used when a pronoun has to be resolved before the full scoring pass. */
    fun inferImmediateGender(name: String): Gender {
        val lower = name.lowercase(Locale.ROOT)
        if (SpeakerLexicon.FEMALE_HONORIFICS.any { NameLexicon.containsWholeTerm(lower, it) }) return Gender.FEMALE
        if (SpeakerLexicon.MALE_HONORIFICS.any { NameLexicon.containsWholeTerm(lower, it) }) return Gender.MALE
        val given = NameLexicon.extractGivenNameToken(name).lowercase(Locale.ROOT)
        if (given in SpeakerLexicon.FEMALE_NAME_LEXICON) return Gender.FEMALE
        if (given in SpeakerLexicon.MALE_NAME_LEXICON) return Gender.MALE
        return Gender.UNKNOWN
    }

    /**
     * Pass 5: balanced alias clustering onto canonical characters.
     *
     * Rules:
     *  1. **Exact title-stripped equality** (`General Shen Xiao` ↔ `Shen Xiao`) merges when
     *     resolved genders do not conflict.
     *  2. **Single-token alias** (`Lin`, `Elder Lin`, `Mei`) merges into a multi-token canonical
     *     target (`Lin Feng`) **only** when that single token uniquely matches **one** compatible
     *     multi-token candidate (no ambiguity across families sharing a surname like `Shen Xiao`
     *     and `Shen Mengyun`).
     *  3. **Gender conflict is always a hard stop**, falling back to honorific gender when
     *     [decisions] has not yet scored a candidate.
     *  4. **No repeated mutation**: only copies evidence into targets when [mergeEvidence] is true,
     *     preventing double/triple counting when the lookup is rebuilt across passes.
     */
    fun buildAliasCanonicalMap(
        evidenceMap: MutableMap<String, CharacterEvidence>,
        decisions: Map<String, GenderDecision>,
        mergeEvidence: Boolean = false
    ): Map<String, String> {
        val entries = evidenceMap.values.toList()
        val aliasToCanon = linkedMapOf<String, String>()

        val decomps = entries.map { ev ->
            val stripped = NameLexicon.stripLeadingHonorific(ev.canonicalName)
            NameDecomp(
                original = ev.canonicalName,
                stripped = stripped,
                tokens = stripped.split(Regex("""\s+""")).filter { it.isNotBlank() },
                hasHonorific = !stripped.equals(ev.canonicalName, ignoreCase = true),
                mentionCount = ev.mentionCount
            )
        }

        val sortedCandidates = decomps.sortedWith(
            compareByDescending<NameDecomp> { !it.hasHonorific && it.tokens.size >= 2 }
                .thenByDescending { it.tokens.size }
                .thenByDescending { it.mentionCount }
                .thenByDescending { it.original.length }
        )
        val rankByOriginal = sortedCandidates.withIndex()
            .associate { (index, decomp) -> NameLexicon.key(decomp.original) to index }

        fun genderOf(name: String): Gender {
            val decided = decisions[NameLexicon.key(name)]?.gender
            if (decided != null && decided != Gender.UNKNOWN && decided != Gender.NEUTRAL) return decided
            return inferImmediateGender(name)
        }

        fun conflicts(a: String, b: String): Boolean {
            val ga = genderOf(a)
            val gb = genderOf(b)
            return (ga == Gender.MALE && gb == Gender.FEMALE) || (ga == Gender.FEMALE && gb == Gender.MALE)
        }

        // Pre-index multi-token canonical candidates by first/last token to enforce uniqueness.
        val multiTokenByToken = mutableMapOf<String, MutableList<NameDecomp>>()
        for (target in sortedCandidates) {
            if (target.tokens.size < 2 || target.hasHonorific) continue
            val first = target.tokens.first().lowercase(Locale.ROOT)
            val last = target.tokens.last().lowercase(Locale.ROOT)
            multiTokenByToken.getOrPut(first) { mutableListOf() }.add(target)
            if (last != first) {
                multiTokenByToken.getOrPut(last) { mutableListOf() }.add(target)
            }
        }

        val parentMap = linkedMapOf<String, String>()

        // A plural or possessive left on the end, before anything else: `Dang Seo-rins` beside
        // `Dang Seo-rin`, `Tieflings` beside `Tiefling`, `Veras` beside `Vera`. The apostrophe in
        // `Vera's` is folded away somewhere in ingestion, leaving the `s` glued to the name, and
        // the variant then survives as its own character with its own voice and half its lines.
        //
        // This cannot go through the ranked matching below, because the longer spelling wins the
        // tie on length: `Veras` would outrank `Vera` and the merge would run the wrong way. The
        // singular is the name, so it wins here by definition — and only when the singular is
        // itself a candidate in this same book, so a name that genuinely ends in `s` (`Reyes`,
        // `Moss`) is never cut down to a different word.
        val byStrippedName = decomps.groupBy { it.stripped.lowercase(Locale.ROOT) }
        for (cand in decomps) {
            val stem = NameLexicon.pluralStem(cand.stripped) ?: continue
            if (stem == cand.stripped.lowercase(Locale.ROOT)) continue
            val target = byStrippedName[stem]
                ?.firstOrNull { !it.original.equals(cand.original, ignoreCase = true) }
                ?: continue
            if (conflicts(cand.original, target.original)) continue
            if (!isWeakerSpellingOfTheSameName(cand, target, evidenceMap)) continue
            parentMap[NameLexicon.key(cand.original)] = target.original
        }

        for (cand in decomps) {
            val candKey = NameLexicon.key(cand.original)
            if (candKey in parentMap) continue
            val candRank = rankByOriginal[candKey] ?: Int.MAX_VALUE
            val candStripped = cand.stripped.lowercase(Locale.ROOT)
            if (candStripped.isEmpty()) {
                parentMap[candKey] = cand.original
                continue
            }

            // 1. Exact title-stripped match (e.g. `General Shen Xiao` -> `Shen Xiao`).
            val exactMatch = sortedCandidates.firstOrNull { target ->
                if (target.original.equals(cand.original, ignoreCase = true)) return@firstOrNull false
                val targetRank = rankByOriginal[NameLexicon.key(target.original)] ?: Int.MAX_VALUE
                if (targetRank >= candRank) return@firstOrNull false
                val targetStripped = target.stripped.lowercase(Locale.ROOT)
                targetStripped == candStripped && !conflicts(cand.original, target.original)
            }

            // 2. Balanced single-token match: merge ONLY when uniquely identifying one compatible
            //    multi-token canonical target (never swallow ambiguous shared surnames).
            val singleTokenMatch = if (exactMatch == null && cand.tokens.size == 1) {
                val single = cand.tokens.first().lowercase(Locale.ROOT)
                val allSharingToken = multiTokenByToken[single].orEmpty()
                    .filter { target ->
                        !target.original.equals(cand.original, ignoreCase = true) &&
                            (rankByOriginal[NameLexicon.key(target.original)] ?: Int.MAX_VALUE) < candRank
                    }
                val compatibleTargets = allSharingToken.filterNot { conflicts(cand.original, it.original) }
                when {
                    // Only one character in scope shares this surname/given name token.
                    allSharingToken.size == 1 && compatibleTargets.size == 1 -> compatibleTargets.single()
                    // Multiple characters share this surname/token, e.g. `Shen Xiao` & `Shen Mengyun`,
                    // but honorific gender narrows it to a unique compatible target? Wait: even with
                    // gender, two brothers could share `Shen` — keep ambiguous title+surname unmerged
                    // unless there is genuinely only one character with that token in the scope.
                    else -> null
                }
            } else {
                null
            }

            parentMap[candKey] = (exactMatch ?: singleTokenMatch)?.original ?: cand.original
        }

        fun findRoot(name: String): String {
            var curr = name
            val visited = mutableSetOf<String>()
            while (true) {
                val key = NameLexicon.key(curr)
                if (!visited.add(key)) break
                val next = parentMap[key] ?: break
                if (next.equals(curr, ignoreCase = true)) break
                curr = next
            }
            return curr
        }

        for (ev in entries) {
            val root = findRoot(ev.canonicalName)
            aliasToCanon[NameLexicon.key(ev.canonicalName)] = root
            if (mergeEvidence) {
                val target = evidenceMap[NameLexicon.key(root)]
                if (target != null && !target.canonicalName.equals(ev.canonicalName, ignoreCase = true)) {
                    target.aliases.add(ev.canonicalName)
                    target.aliases.addAll(ev.aliases)
                    target.malePronounWeight += ev.malePronounWeight
                    target.femalePronounWeight += ev.femalePronounWeight
                    target.neutralPronounWeight += ev.neutralPronounWeight
                    target.malePronounHits += ev.malePronounHits
                    target.femalePronounHits += ev.femalePronounHits
                    target.detectedTitles.addAll(ev.detectedTitles)
                    ev.evidenceSnippets.forEach { snippet ->
                        if (target.evidenceSnippets.size < 5 &&
                            target.evidenceSnippets.none { it.equals(snippet, ignoreCase = true) }
                        ) {
                            target.evidenceSnippets.add(snippet)
                        }
                    }
                }
            }
        }

        return aliasToCanon
    }

    /**
     * True when [candidate] is a weaker spelling of [target] rather than a second person.
     *
     * A trailing `s` is not proof of anything on its own: `Sam` and `Sams` are two people with two
     * speech tags between them, and merging them gave every one of their lines to `Sam`. What
     * makes `Dang Seo-rins` a variant of `Dang Seo-rin` is that it never speaks for itself — it
     * has no speech tag of its own, no title, and fewer mentions than the name it would merge
     * into. A name that the book attributes a line to is a person, and is left alone.
     */
    private fun isWeakerSpellingOfTheSameName(
        candidate: NameDecomp,
        target: NameDecomp,
        evidenceMap: Map<String, CharacterEvidence>
    ): Boolean {
        val cand = evidenceMap[NameLexicon.key(candidate.original)] ?: return false
        val tgt = evidenceMap[NameLexicon.key(target.original)] ?: return false
        if (cand.speechTagHits > 0 || cand.speechSubjectHits > 0) return false
        if (NameLexicon.hasTitleToken(candidate.original)) return false
        return cand.mentionCount <= tgt.mentionCount
    }

    /** What one chapter contributes: the cast it earned, and the names it only suspects. */
    internal data class CastBuild(
        val profiles: List<CharacterProfile>,
        val candidates: List<CastCandidate>
    )

    /**
     * Builds the chapter's [CharacterProfile] list, merged with whatever the cast already holds,
     * and the [CastCandidate] list for the names that did not earn a place.
     */
    fun buildMergedProfiles(
        evidenceMap: Map<String, CharacterEvidence>,
        aliasLookup: Map<String, String>,
        decisions: Map<String, GenderDecision>,
        quotes: List<QuoteExtraction>,
        existingCast: List<CharacterProfile>
    ): CastBuild {
        val existingByName = existingCast.associateBy { NameLexicon.key(it.canonicalName) }
        val speakingCounts = quotes.mapNotNull { it.speaker }
            .groupingBy { NameLexicon.key(aliasLookup[NameLexicon.key(it)] ?: it) }
            .eachCount()

        val groupedByCanon = linkedMapOf<String, MutableList<CharacterEvidence>>()
        for (ev in evidenceMap.values) {
            val canon = aliasLookup[NameLexicon.key(ev.canonicalName)] ?: ev.canonicalName
            groupedByCanon.getOrPut(NameLexicon.key(canon)) { mutableListOf() }.add(ev)
        }

        val profiles = mutableListOf<CharacterProfile>()
        val candidates = mutableListOf<CastCandidate>()
        for ((canonKey, group) in groupedByCanon) {
            if (canonKey == NameLexicon.key(CharacterVoiceCatalogNames.NARRATOR)) continue
            val primaryName = group.firstOrNull { NameLexicon.key(it.canonicalName) == canonKey }?.canonicalName
                ?: group.first().canonicalName
            val allAliases = group.flatMap { it.aliases + it.canonicalName }
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(primaryName, ignoreCase = true) }
                .distinctBy { NameLexicon.key(it) }
            val mentions = group.sumOf { it.mentionCount }
            val spokeInChapter = (speakingCounts[canonKey] ?: 0) > 0
            val wasInExistingCast = canonKey in existingByName
            val totalMaleWeight = group.sumOf { it.malePronounWeight }
            val totalFemaleWeight = group.sumOf { it.femalePronounWeight }
            val totalNeutralWeight = group.sumOf { it.neutralPronounWeight }
            val totalMaleHits = group.sumOf { it.malePronounHits }
            val totalFemaleHits = group.sumOf { it.femalePronounHits }
            val snippets = group.flatMap { it.evidenceSnippets }
                .map { it.trim() }
                .filter { it.isNotEmpty() }
                .distinctBy { it.lowercase(Locale.ROOT) }
                .take(5)

            // The line count used to be added to the mention count here, and every one of those
            // lines had already been counted as a mention when the paragraph was scanned. One
            // occurrence therefore read as two, and a character with a hundred lines looked
            // twice as central as they were. The speaking count still decides the order of the
            // cast; it is no longer a second vote on how often the name occurs.
            val speechTags = group.sumOf { it.speechTagHits }

            // A word the book uses mostly as the object of a preposition — `in Japan`, `to
            // Kyoto` — is a place, an adjective or a common noun, however many lines a bad
            // attribution handed it. No word list: the count of uses is what separates the two,
            // so it carries to the next book unchanged.
            val prepositional = group.sumOf { it.prepositionalMentions }
            val bare = group.sumOf { it.bareMentions }
            val speechSubject = group.sumOf { it.speechSubjectHits }
            val personUses = NameUses(
                verbAdjacent = group.sumOf { it.verbAdjacentHits },
                possessor = group.sumOf { it.possessorHits },
                addressed = group.sumOf { it.addressedHits }
            )
            // A bad attribution hands a place a line — `"We will win," Japan said` — so a
            // single speech-subject use cannot rescue it. What settles it is which use the book
            // repeats: four prepositional uses against one speech verb is a place with a mistake
            // on it, not a person.
            val usedLikeAPlace = !wasInExistingCast &&
                !NameLexicon.hasTitleToken(primaryName) &&
                speechSubject < prepositional &&
                NameUses(prepositional, bare).mostlyPrepositional

            // Named constantly, never used as a person: `Chinese medicine`, `Buddhist concept`,
            // `Tiger's Roar`. The decoder will happily hand one of these a line, and being handed
            // a line is not evidence that anybody is there — so the cast has to ask the text.
            // A reader's existing entry, or a title, settles it without asking.
            val usedAsAPerson = wasInExistingCast ||
                group.any { it.seededAsPerson } ||
                NameLexicon.isUsedAsAPerson(personUses, primaryName)

            // Auto-add only a character the chapter proves speaks. Repeated mentions used
            // to be enough, which is how two chapters produced eighty-three entries —
            // place names, titles and one-off nouns included. A name that never speaks is
            // offered as a candidate instead, with the line that triggered it, and the
            // reader decides.
            if (usedLikeAPlace || !usedAsAPerson || (!spokeInChapter && !wasInExistingCast)) {
                val suspect = decisions[canonKey]
                candidates.add(
                    CastCandidate(
                        canonicalName = primaryName,
                        aliases = allAliases,
                        gender = suspect?.gender ?: Gender.NEUTRAL,
                        confidence = CastConfidence.of(suspect?.confidence ?: 0.5f, mentions, speechTags),
                        mentionCount = mentions.coerceAtLeast(1),
                        triggerLine = if (usedLikeAPlace) {
                            "Named $prepositional times after a preposition, never beside a speech verb"
                        } else if (!usedAsAPerson) {
                            "Named ${mentions.coerceAtLeast(1)} times, never as the subject of a verb"
                        } else {
                            group.firstNotNullOfOrNull {
                                it.firstMentionLine.takeIf { line -> line.isNotBlank() }
                            }.orEmpty()
                        },
                        firstParagraphIndex = group
                            .map { it.firstParagraphIndex }
                            .filter { it >= 0 }
                            .minOrNull() ?: -1
                    )
                )
                continue
            }

            val decision = decisions[canonKey]
            val gender = decision?.gender ?: Gender.NEUTRAL
            val confidence = CastConfidence.of(decision?.confidence ?: 0.5f, mentions, speechTags)
            val existing = existingByName[canonKey]
            val titles = group.flatMap { it.detectedTitles }.distinct()
            val archetype = existing?.archetype?.takeIf { it.isNotBlank() }
                ?: when {
                    titles.isNotEmpty() ->
                        "${titles.first()} • ${if (spokeInChapter) "Speaking character" else "Story character"}"
                    spokeInChapter -> "Speaking character"
                    else -> "Story character"
                }

            profiles.add(
                CharacterProfile(
                    canonicalName = primaryName,
                    aliases = (existing?.aliases.orEmpty() + allAliases).distinctBy { NameLexicon.key(it) },
                    gender = gender,
                    confidence = confidence,
                    mentionCount = mentions.coerceAtLeast(1),
                    speechTagHits = speechTags,
                    archetype = archetype,
                    assignedVoiceId = existing?.assignedVoiceId.orEmpty(),
                    assignedEnginePackage = existing?.assignedEnginePackage.orEmpty(),
                    assignedLocaleTag = existing?.assignedLocaleTag.orEmpty(),
                    colorHex = existing?.colorHex.orEmpty(),
                    malePronounWeight = totalMaleWeight,
                    femalePronounWeight = totalFemaleWeight,
                    neutralPronounWeight = totalNeutralWeight,
                    malePronounHits = totalMaleHits,
                    femalePronounHits = totalFemaleHits,
                    evidenceSnippets = snippets
                )
            )
        }

        return CastBuild(
            profiles = profiles.sortedWith(
                compareByDescending<CharacterProfile> {
                    speakingCounts[NameLexicon.key(it.canonicalName)] ?: 0
                }
                    .thenByDescending { it.mentionCount }
                    .thenBy { NameLexicon.key(it.canonicalName) }
            ),
            candidates = candidates
                .distinctBy { NameLexicon.key(it.canonicalName) }
                .sortedWith(
                    compareByDescending<CastCandidate> { it.mentionCount }
                        .thenBy { NameLexicon.key(it.canonicalName) }
                )
                .take(MAX_CANDIDATES)
        )
    }

    private companion object {
        /** Enough to review, few enough to read: the tail is never the interesting part. */
        const val MAX_CANDIDATES = 40
    }
}
