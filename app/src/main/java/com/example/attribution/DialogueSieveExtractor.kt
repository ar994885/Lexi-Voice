package com.example.attribution

import java.util.Locale

/**
 * Quoted-text scanning: finding quote spans, splitting a paragraph into quote / narrative parts and
 * (for the aligner) comparing a reader sentence against a quote.
 */
internal object DialogueText {

    /**
     * Finds every quoted span in [text], handling straight quotes, typographic quotes, guillemets
     * and corner brackets, and tolerating an unclosed quote at the end of the paragraph.
     *
     * Returns half-open ranges: `first` is the opening quote character, `second` is one past the
     * closing quote character.
     */
    fun findQuotedRanges(text: String): List<Pair<Int, Int>> {
        val ranges = mutableListOf<Pair<Int, Int>>()
        var i = 0
        val n = text.length
        while (i < n) {
            val ch = text[i]
            if (ch == '"' || ch == '\u201C' || ch == '\u00AB' || ch == '\u300C') {
                val closeTarget = when (ch) {
                    '\u201C' -> '\u201D'
                    '\u00AB' -> '\u00BB'
                    '\u300C' -> '\u300D'
                    else -> '"'
                }
                var j = i + 1
                while (j < n) {
                    val cj = text[j]
                    if (cj == closeTarget || (ch == '\u201C' && cj == '"') || (ch == '"' && cj == '\u201D')) {
                        ranges.add(i to (j + 1))
                        i = j + 1
                        break
                    }
                    j++
                }
                if (j >= n) {
                    // Unclosed quote: treat the rest of the paragraph as dialogue.
                    if (n - i > 2) ranges.add(i to n)
                    break
                }
            } else {
                i++
            }
        }
        return ranges
    }

    /** Replaces every quoted span with a single space, leaving the narration intact. */
    fun stripQuotedSpans(text: String): String {
        val ranges = findQuotedRanges(text)
        if (ranges.isEmpty()) return text
        val sb = StringBuilder()
        var cursor = 0
        for ((start, end) in ranges) {
            if (start > cursor) sb.append(text, cursor, start)
            sb.append(' ')
            cursor = end
        }
        if (cursor < text.length) sb.append(text, cursor, text.length)
        return sb.toString()
    }

    fun containsDialogueQuotes(text: String): Boolean =
        text.contains('"') || text.contains('\u201C') || text.contains('\u201D') ||
            text.contains('\u00AB') || text.contains('\u300C')

    fun stripOuterQuotes(text: String): String = text.trim()
        .trim('"', '\u201C', '\u201D', '\u2018', '\u2019', '\u00AB', '\u00BB', '\u300C', '\u300D')
        .trim()

    /** Share of the smaller token set that both strings have in common, used for fuzzy alignment. */
    fun tokenOverlapRatio(a: String, b: String): Float {
        val tokensA = a.lowercase(Locale.ROOT).split(Regex("[^a-z0-9']+")).filter { it.length >= 2 }.toSet()
        val tokensB = b.lowercase(Locale.ROOT).split(Regex("[^a-z0-9']+")).filter { it.length >= 2 }.toSet()
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0f
        return tokensA.intersect(tokensB).size.toFloat() / minOf(tokensA.size, tokensB.size).toFloat()
    }
}

/**
 * Pass 1 and Pass 2 of the pipeline: the deterministic, rule-based half.
 *
 * Pass 1 pulls every quoted span out of the paragraph with its immediate pre-quote and post-quote
 * narrative and tries to read an explicit speech tag out of those spans (`said Lin`, `Lin said`,
 * `he whispered`). Anything it resolves is treated as an anchor at confidence 1.0.
 *
 * Pass 2 then runs the BookNLP-style sieves over whatever is left:
 *  - Sieve A: vocatives inside the quote are hard-excluded from being its speaker.
 *  - Sieve B: a subject performing a physical beat next to the quote is the speaker.
 *  - Sieve C: a pronoun in the tag resolves backwards to the nearest gender-compatible antecedent.
 */
internal class DialogueSieveExtractor {

    /**
     * Extracts every quote in [paragraphs] and runs Pass 1 over it.
     *
     * @param aliasLookupProvider read lazily because the alias map is rebuilt whenever Pass 1
     *   discovers a new name.
     */
    fun extractQuotes(
        paragraphs: List<ParagraphNode>,
        paragraphSceneIds: IntArray,
        collector: CharacterEvidenceCollector,
        aliasLookupProvider: () -> Map<String, String>,
        firstPersonName: String?
    ): List<QuoteExtraction> {
        val quotes = mutableListOf<QuoteExtraction>()
        var nextQuoteId = 0

        for (pIdx in paragraphs.indices) {
            val p = paragraphs[pIdx]
            if (p.isSceneBreak || p.rawText.isBlank()) continue
            val text = p.rawText
            val spans = DialogueText.findQuotedRanges(text)
            if (spans.isEmpty()) continue

            val allParaQuotes = mutableListOf<QuoteExtraction>()
            val speechParaQuotes = mutableListOf<QuoteExtraction>()
            for (sIdx in spans.indices) {
                val (qStart, qEnd) = spans[sIdx]
                val prevEnd = if (sIdx > 0) spans[sIdx - 1].second else 0
                val nextStart = if (sIdx + 1 < spans.size) spans[sIdx + 1].first else text.length

                val preRaw = text.substring(prevEnd, qStart)
                val postRaw = text.substring(qEnd, nextStart)
                val preContext = preRaw.trim()
                val postContext = postRaw.trim()
                val quoteBody = text.substring(qStart + 1, (qEnd - 1).coerceAtLeast(qStart + 1)).trim()

                val q = QuoteExtraction(
                    quoteId = nextQuoteId++,
                    paragraphIndex = pIdx,
                    sceneId = paragraphSceneIds[pIdx],
                    orderInParagraph = sIdx,
                    quoteText = quoteBody,
                    preContext = preContext,
                    postContext = postContext,
                    fullParagraphText = text,
                    startOffset = qStart,
                    endOffset = qEnd
                )

                val nonSpeechClass = NonSpeechClassifier.classifyNonSpeech(quoteBody, preContext, text)
                if (nonSpeechClass != null) {
                    q.isNonSpeech = true
                    q.nonSpeechClass = nonSpeechClass
                    q.speaker = null
                    q.confidence = 0f
                    q.method = AttributionMethod.NARRATOR
                    allParaQuotes.add(q)
                    continue
                }

                // Post-quote tags first: "Wait," said Lin, "don't open that door."
                val postMatch = matchExplicitAttribution(
                    postContext, isPostQuote = true, firstPersonName = firstPersonName
                )
                val preMatch = if (postMatch == null) {
                    matchExplicitAttribution(
                        preContext, isPostQuote = false, firstPersonName = firstPersonName
                    )
                } else {
                    null
                }

                val chosen = postMatch ?: preMatch
                if (chosen != null) {
                    q.tagAnchorPosition = if (postMatch != null) qEnd else qStart
                    if (chosen.speakerName != null) {
                        // The name is already in the evidence table: it was counted when the
                        // paragraph was scanned. What the tag adds is proof this name speaks, and
                        // counting it as another mention made one occurrence read as three.
                        val canon = collector.recordSpeechEvidence(chosen.speakerName, text, paragraphIndex = pIdx)
                        q.speaker = aliasLookupProvider()[NameLexicon.key(canon)] ?: canon
                        q.confidence = chosen.confidence
                        q.method = chosen.method
                        q.deliveryCue = chosen.deliveryCue
                    } else if (chosen.pronoun != null) {
                        q.rawTargetPronoun = chosen.pronoun.lowercase(Locale.ROOT)
                        q.deliveryCue = chosen.deliveryCue
                    }
                }
                q.isInnerThought = NonSpeechClassifier.isInnerThought(preContext, postContext, q.deliveryCue)
                speechParaQuotes.add(q)
                allParaQuotes.add(q)
            }

            linkSplitQuotes(speechParaQuotes)
            quotes.addAll(allParaQuotes)
        }
        return quotes
    }

    /**
     * Links `"Wait," said Lin, "don't open that door."` so both halves share one speaker.
     *
     * A bridge is a split when it is short and either continues the sentence (lowercase
     * continuation, comma, ellipsis, dash) or carries a speech tag. A full stop followed by a
     * capital starts a new utterance, which may well be someone else.
     */
    private fun linkSplitQuotes(paraQuotes: List<QuoteExtraction>) {
        if (paraQuotes.size < 2) return
        for (i in 0 until paraQuotes.size - 1) {
            val first = paraQuotes[i]
            val second = paraQuotes[i + 1]
            val bridge = first.postContext.trim()
            if (!isSplitQuoteBridge(bridge, first.quoteText, second.quoteText)) continue

            first.splitPartnerQuoteId = second.quoteId
            second.splitPartnerQuoteId = first.quoteId

            val (resolved, pending) = when {
                first.speaker != null -> first to second
                second.speaker != null -> second to first
                else -> null to null
            }
            if (resolved != null && pending != null) {
                pending.speaker = resolved.speaker
                pending.confidence = resolved.confidence
                pending.method = resolved.method
                pending.deliveryCue = resolved.deliveryCue
            }
            if (first.rawTargetPronoun != null && second.rawTargetPronoun == null) {
                second.rawTargetPronoun = first.rawTargetPronoun
                second.deliveryCue = first.deliveryCue
            } else if (second.rawTargetPronoun != null && first.rawTargetPronoun == null) {
                first.rawTargetPronoun = second.rawTargetPronoun
                first.deliveryCue = second.deliveryCue
            }
            if (first.isInnerThought || second.isInnerThought) {
                first.isInnerThought = true
                second.isInnerThought = true
            }
        }
    }

    fun isSplitQuoteBridge(bridge: String, firstQuote: String, secondQuote: String): Boolean {
        if (bridge.length > 95) return false
        // A bridge that closes one sentence and opens another ("…," she said. Marcus shook his
        // head.) separates two utterances, which may well have two speakers.
        if (INTERNAL_SENTENCE_BREAK.containsMatchIn(bridge)) return false
        val secondStartsLower = secondQuote.firstOrNull()?.isLowerCase() == true
        val continuesSentence = firstQuote.trimEnd().lastOrNull() in TERMINAL_CONTINUATIONS
        val bridgeCarriesTag = NameLexicon.words(bridge.lowercase(Locale.ROOT))
            .any { it in SpeakerLexicon.SPEECH_VERB_SET }
        val bridgeEndsOpen = bridge.trimEnd().lastOrNull() in TERMINAL_CONTINUATIONS
        // A bridge that closes a sentence and opens a capitalised one is a new utterance.
        val closesSentence = bridge.trimEnd().endsWith(".") || bridge.trimEnd().endsWith("!")
        if (closesSentence && !secondStartsLower && !bridgeCarriesTag) return false
        return secondStartsLower || continuesSentence || bridgeCarriesTag || bridgeEndsOpen
    }

    /** What Pass 1 read out of one side of a quote. */
    internal data class ExplicitMatch(
        val speakerName: String?,
        val pronoun: String?,
        val deliveryCue: String,
        val method: AttributionMethod,
        val confidence: Float = 1.0f
    )

    private fun matchExplicitAttribution(
        contextSpan: String,
        isPostQuote: Boolean,
        firstPersonName: String?
    ): ExplicitMatch? {
        if (contextSpan.isBlank()) return null
        val cleaned = contextSpan.trim()

        fun firstPersonMatch(verb: String) = ExplicitMatch(
            speakerName = firstPersonName?.takeIf { it.isNotBlank() } ?: "I",
            pronoun = null,
            deliveryCue = verb,
            method = AttributionMethod.FIRST_PERSON
        )

        if (isPostQuote) {
            // 1. Pronoun + verb: `"…," he said`
            SpeakerLexicon.POST_PRONOUN_VERB_REGEX.find(cleaned)?.let { m ->
                val pron = m.groupValues[1].lowercase(Locale.ROOT)
                val verb = m.groupValues[2].lowercase(Locale.ROOT)
                if (pron == "i") return firstPersonMatch(verb)
                return ExplicitMatch(null, pron, verb, AttributionMethod.HOBBS_PRONOUN)
            }
            // 2. Verb + pronoun: `"…," said he`
            SpeakerLexicon.POST_VERB_PRONOUN_REGEX.find(cleaned)?.let { m ->
                val verb = m.groupValues[1].lowercase(Locale.ROOT)
                val pron = m.groupValues[2].lowercase(Locale.ROOT)
                return ExplicitMatch(null, pron, verb, AttributionMethod.HOBBS_PRONOUN)
            }
            // 3. Verb + name + participle: `"…," said Lin, turning away.`
            SpeakerLexicon.POST_VERB_SUBJECT_PARTICIPLE_REGEX.find(cleaned)?.let { m ->
                val verb = m.groupValues[1].lowercase(Locale.ROOT)
                val validName = NameLexicon.normalizeCandidateName(m.groupValues[2])
                if (validName != null) {
                    return ExplicitMatch(validName, null, verb, AttributionMethod.EXPLICIT_REGEX)
                }
            }
            // 4. Subject + verb: `"…," Elder Chen said`
            SpeakerLexicon.POST_SUBJECT_VERB_REGEX.find(cleaned)?.let { m ->
                val rawSubj = m.groupValues[1]
                val verb = m.groupValues[2].lowercase(Locale.ROOT)
                val validName = NameLexicon.normalizeCandidateName(rawSubj)
                if (validName != null) {
                    return ExplicitMatch(validName, null, verb, AttributionMethod.EXPLICIT_REGEX)
                }
            }
            // 5. Verb + subject: `"…," said Elder Chen`
            SpeakerLexicon.POST_VERB_SUBJECT_REGEX.find(cleaned)?.let { m ->
                val verb = m.groupValues[1].lowercase(Locale.ROOT)
                val rawSubj = m.groupValues[2]
                val validName = NameLexicon.normalizeCandidateName(rawSubj)
                if (validName != null) {
                    return ExplicitMatch(validName, null, verb, AttributionMethod.EXPLICIT_REGEX)
                }
            }
        } else {
            // Pre-quote tags sit at the very end of the pre-quote narrative.
            SpeakerLexicon.PRE_SUBJECT_VERB_REGEX.findAll(cleaned).lastOrNull()?.let { m ->
                val rawSubj = m.groupValues[1]
                val verb = m.groupValues[2].lowercase(Locale.ROOT)
                val validName = NameLexicon.normalizeCandidateName(rawSubj)
                if (validName != null) {
                    return ExplicitMatch(validName, null, verb, AttributionMethod.EXPLICIT_REGEX)
                }
            }
            SpeakerLexicon.PRE_PRONOUN_VERB_REGEX.findAll(cleaned).lastOrNull()?.let { m ->
                val pron = m.groupValues[1].lowercase(Locale.ROOT)
                val verb = m.groupValues[2].lowercase(Locale.ROOT)
                if (pron == "i") return firstPersonMatch(verb)
                return ExplicitMatch(null, pron, verb, AttributionMethod.HOBBS_PRONOUN)
            }
            // Colon-introduced speech: `Lin Xiao smiled coldly: "..."` / `Elder Chen: "..."` / `He laughed: "..."`
            if (cleaned.endsWith(':') || cleaned.endsWith('\uFF1A')) {
                matchColonIntroducedAttribution(cleaned, firstPersonName)?.let { return it }
            }
        }
        return null
    }

    private fun matchColonIntroducedAttribution(
        cleaned: String,
        firstPersonName: String?
    ): ExplicitMatch? {
        val body = cleaned.dropLast(1).trim()
        if (body.isEmpty()) return null
        val clauseStart = body.lastIndexOfAny(charArrayOf('.', '!', '?'))
        val clause = if (clauseStart >= 0) body.substring(clauseStart + 1).trim() else body
        if (clause.isEmpty() || clause.length > 90) return null

        // `He smiled coldly:` / `She stepped forward:` / `I sighed:`
        COLON_PRONOUN_ACTION_REGEX.find(clause)?.let { m ->
            val pron = m.groupValues[1].lowercase(Locale.ROOT)
            val verb = m.groupValues[2].lowercase(Locale.ROOT)
            if (pron == "i") {
                return ExplicitMatch(
                    speakerName = firstPersonName?.takeIf { it.isNotBlank() } ?: "I",
                    pronoun = null,
                    deliveryCue = verb,
                    method = AttributionMethod.FIRST_PERSON,
                    confidence = 0.90f
                )
            }
            return ExplicitMatch(null, pron, verb, AttributionMethod.HOBBS_PRONOUN, confidence = 0.90f)
        }

        // `Lin Xiao smiled coldly:` — use the clause's leading active subject so `A looked at B:` picks A.
        COLON_SUBJECT_ACTION_REGEX.find(clause)?.let { m ->
            val validName = NameLexicon.normalizeCandidateName(m.groupValues[1])
            val verb = m.groupValues[2].lowercase(Locale.ROOT)
            if (validName != null && verb !in SpeakerLexicon.STATIVE_NON_SPEAKER_VERBS &&
                NameLexicon.key(validName) !in NON_COLON_LABELS
            ) {
                return ExplicitMatch(validName, null, verb, AttributionMethod.EXPLICIT_REGEX, confidence = 0.90f)
            }
        }

        // Bare label script format: `Elder Chen:` / `Marcus:`
        if (COLON_BARE_NAME_REGEX.matches(clause)) {
            val validName = NameLexicon.normalizeCandidateName(clause)
            if (validName != null && NameLexicon.key(validName) !in NON_COLON_LABELS) {
                return ExplicitMatch(validName, null, "", AttributionMethod.EXPLICIT_REGEX, confidence = 0.90f)
            }
        }
        return null
    }

    // ---------------------------------------------------------------------------------------
    // Pass 2
    // ---------------------------------------------------------------------------------------

    /**
     * Runs the three deterministic sieves over [quotes] in order. Quotes that Pass 1 anchored at
     * 1.0 are left alone; everything else can be improved by a later sieve, never downgraded.
     */
    fun runSieves(
        quotes: List<QuoteExtraction>,
        paragraphs: List<ParagraphNode>,
        paragraphSceneIds: IntArray,
        paragraphMentionPositions: Array<List<Pair<String, Int>>>,
        collector: CharacterEvidenceCollector,
        aliasLookup: Map<String, String>,
        genderOf: (String) -> Gender
    ) {
        val knownNames = buildKnownNamesSet(collector.evidenceMap(), aliasLookup)

        // ---- Sieve A: vocative exclusion (hard constraint, runs before B and C) ----
        for (q in quotes) {
            if (q.isNonSpeech) continue
            val addressees = extractVocativeAddressees(q.quoteText, knownNames, aliasLookup)
            // Being addressed is evidence of a person, and it is the only evidence some characters
            // ever get: named inside someone else's line and given their own line by the decoder.
            addressees.forEach { collector.recordAddressed(it, q.quoteText) }
            q.excludedSpeakers.addAll(addressees)
            val currentSpeaker = q.speaker
            if (currentSpeaker != null && q.method != AttributionMethod.EXPLICIT_REGEX &&
                isSpeakerExcluded(currentSpeaker, q.excludedSpeakers, aliasLookup)
            ) {
                q.speaker = null
                q.confidence = 0f
            }
        }
        // A split quote is one utterance, so its exclusions apply to both halves.
        val quoteById = quotes.associateBy { it.quoteId }
        for (q in quotes) {
            if (q.isNonSpeech) continue
            val partner = q.splitPartnerQuoteId?.let { quoteById[it] } ?: continue
            q.excludedSpeakers.addAll(partner.excludedSpeakers)
            partner.excludedSpeakers.addAll(q.excludedSpeakers)
        }

        // ---- Self-introduction inside dialogue: `"I am Elena."` ----
        for (q in quotes) {
            if (q.isNonSpeech || q.speaker != null && q.confidence >= 0.88f) continue
            val selfIntro = findSelfIntroductionSpeaker(q.quoteText, knownNames, aliasLookup) ?: continue
            if (isSpeakerExcluded(selfIntro, q.excludedSpeakers, aliasLookup)) continue
            q.speaker = selfIntro
            q.confidence = 0.88f
            q.method = AttributionMethod.EXPLICIT_REGEX
        }

        // ---- Sieve B: subject-action beat ----
        for (q in quotes) {
            if (q.isNonSpeech) continue
            if (q.speaker != null && q.confidence >= 0.85f) continue
            if (q.rawTargetPronoun != null) continue // Sieve C owns this one.

            val beat = findSubjectActionBeatSpeaker(
                quote = q,
                paragraphs = paragraphs,
                paragraphSceneIds = paragraphSceneIds,
                paragraphMentionPositions = paragraphMentionPositions,
                aliasLookup = aliasLookup
            ) ?: continue
            if (isSpeakerExcluded(beat.name, q.excludedSpeakers, aliasLookup)) continue

            val canon = aliasLookup[NameLexicon.key(beat.name)] ?: beat.name
            // Evidence, not a mention: the paragraph scan already counted this name.
            collector.recordSpeechEvidence(canon, q.fullParagraphText, paragraphIndex = q.paragraphIndex)
            if (q.speaker == null || beat.confidence > q.confidence) {
                q.speaker = canon
                q.confidence = beat.confidence
                q.method = AttributionMethod.ACTION_BEAT
            }
        }

        // ---- Sieve C: backward Hobbs pronoun resolution ----
        for (q in quotes) {
            if (q.isNonSpeech) continue
            if (q.speaker != null && q.confidence >= 0.72f) continue

            val targetPronoun = q.rawTargetPronoun
                ?: detectActionBeatPronoun(q.preContext, q.postContext)
                ?: continue
            val requiredGender = when (targetPronoun.lowercase(Locale.ROOT)) {
                "he", "him", "his" -> Gender.MALE
                "she", "her", "hers" -> Gender.FEMALE
                else -> null
            } ?: continue

            val resolved = resolveHobbsPronounAntecedent(
                quote = q,
                requiredGender = requiredGender,
                allQuotes = quotes,
                paragraphs = paragraphs,
                paragraphSceneIds = paragraphSceneIds,
                paragraphMentionPositions = paragraphMentionPositions,
                aliasLookup = aliasLookup,
                genderOf = genderOf
            ) ?: continue

            if (q.speaker == null || q.confidence < 0.74f) {
                q.speaker = resolved
                q.confidence = 0.74f
                q.method = AttributionMethod.HOBBS_PRONOUN
            }
        }
    }

    private fun findSelfIntroductionSpeaker(
        quoteText: String,
        knownNames: Set<String>,
        aliasLookup: Map<String, String>
    ): String? {
        for (m in SELF_INTRO_REGEX.findAll(quoteText)) {
            val end = m.range.last + 1
            if (end < quoteText.length) {
                val tail = quoteText.substring(end)
                if (tail.startsWith("'s", ignoreCase = true) || tail.startsWith("\u2019s", ignoreCase = true)) {
                    continue
                }
            }
            val raw = m.groupValues[1].trim().trimEnd('.', ',', '!', '?', ';', ':')
            val key = NameLexicon.key(raw)
            aliasLookup[key]?.let { return it }
            if (key in knownNames) return raw
        }
        return null
    }

    /** A character addressed inside the quote, plus the confidence that we read the address right. */
    fun extractVocativeAddressees(
        quoteText: String,
        knownNames: Set<String>,
        aliasLookup: Map<String, String>
    ): Set<String> {
        val excluded = linkedSetOf<String>()
        if (quoteText.isBlank()) return excluded

        for (regex in SpeakerLexicon.VOCATIVE_REGEXES) {
            for (m in regex.findAll(quoteText)) {
                val rawCandidate = m.groupValues[1].trim()
                val clean = normalizeVocativeCandidate(rawCandidate, knownNames, aliasLookup) ?: continue
                val canon = aliasLookup[NameLexicon.key(clean)] ?: clean
                excluded.add(canon)
                excluded.add(clean)
            }
        }
        return excluded
    }

    private fun normalizeVocativeCandidate(
        raw: String,
        knownNames: Set<String>,
        aliasLookup: Map<String, String>
    ): String? {
        val trimmed = raw.trim().trim(*",.!?;:\"'\u201C\u201D".toCharArray())
        if (trimmed.isEmpty()) return null
        val lower = NameLexicon.key(trimmed)
        if (lower in SpeakerLexicon.NON_NAME_WORDS) return null
        if (lower in SpeakerLexicon.VOCATIVE_GREETINGS) return null
        aliasLookup[lower]?.let { return it }
        if (lower in knownNames) return trimmed
        // A capitalised proper name in a clear vocative slot is enough.
        return NameLexicon.normalizeCandidateName(trimmed)
    }

    /** The actor of a physical beat, and how much we trust that the beat belongs to this quote. */
    internal data class ActionBeat(val name: String, val confidence: Float)

    private fun findSubjectActionBeatSpeaker(
        quote: QuoteExtraction,
        paragraphs: List<ParagraphNode>,
        paragraphSceneIds: IntArray,
        paragraphMentionPositions: Array<List<Pair<String, Int>>>,
        aliasLookup: Map<String, String>
    ): ActionBeat? {
        // 1. A beat in the same paragraph, immediately before or after the quote.
        for (span in listOf(quote.preContext, quote.postContext)) {
            if (span.isBlank()) continue
            extractActiveSubjectFromSpan(span, aliasLookup)?.let { return ActionBeat(it, 0.85f) }
        }

        // 2. Exactly one character in the same paragraph and no negated speech pattern.
        val sameParaNames = paragraphMentionPositions.getOrNull(quote.paragraphIndex).orEmpty()
            .map { aliasLookup[NameLexicon.key(it.first)] ?: it.first }
            .distinctBy { NameLexicon.key(it) }
            .filterNot { isSpeakerExcluded(it, quote.excludedSpeakers, aliasLookup) }

        val narrativeOnly = DialogueText.stripQuotedSpans(quote.fullParagraphText)
        if (sameParaNames.size == 1 && !hasNegatedSpeechPattern(narrativeOnly)) {
            return ActionBeat(sameParaNames.first(), 0.85f)
        }

        // 3. The next paragraph opens with a speech lead-in (`As Elena spoke...`) or a *reaction*
        //    beat and names exactly one character, and that paragraph is pure narration.
        val nextIndex = quote.paragraphIndex + 1
        val next = paragraphs.getOrNull(nextIndex) ?: return null
        if (next.isSceneBreak || next.rawText.isBlank()) return null
        if (paragraphSceneIds.getOrNull(nextIndex) != quote.sceneId) return null
        if (DialogueText.containsDialogueQuotes(next.rawText)) return null

        val nextNames = paragraphMentionPositions.getOrNull(nextIndex).orEmpty()
            .map { aliasLookup[NameLexicon.key(it.first)] ?: it.first }
            .distinctBy { NameLexicon.key(it) }
            .filterNot { isSpeakerExcluded(it, quote.excludedSpeakers, aliasLookup) }

        val openingSentence = firstSentence(next.rawText)
        // 3a. Next-paragraph speech lead-in (`As Lin spoke, ...` / `Lin said that ...`)
        NEXT_PARA_SPEECH_LEAD_REGEX.find(openingSentence)?.let { m ->
            val rawName = NameLexicon.normalizeCandidateName(m.groupValues[1])
            if (rawName != null) {
                val canon = aliasLookup[NameLexicon.key(rawName)] ?: rawName
                if (!isSpeakerExcluded(canon, quote.excludedSpeakers, aliasLookup) &&
                    (nextNames.isEmpty() || nextNames.any { NameLexicon.key(it) == NameLexicon.key(canon) })
                ) {
                    return ActionBeat(canon, 0.82f)
                }
            }
        }

        if (next.rawText.length > REACTION_PARAGRAPH_MAX_CHARS) return null
        if (nextNames.size != 1) return null
        val beatVerb = openingBeatVerb(openingSentence) ?: return null
        if (beatVerb !in SpeakerLexicon.REACTION_BEAT_VERBS) return null
        val openingBeat = extractActiveSubjectFromSpan(openingSentence, aliasLookup) ?: return null
        val canon = aliasLookup[NameLexicon.key(openingBeat)] ?: openingBeat
        if (!canon.equals(nextNames.first(), ignoreCase = true)) return null
        return ActionBeat(canon, 0.78f)
    }

    /**
     * Returns the single distinct active speech/action subject named immediately beside [quote],
     * or `null` when zero or multiple characters are active there. Used by the proximity self-audit.
     */
    fun findSoleActiveBeatSpeaker(
        quote: QuoteExtraction,
        aliasLookup: Map<String, String>
    ): String? {
        val found = linkedSetOf<String>()
        for (span in listOf(quote.preContext, quote.postContext)) {
            val cleaned = span.trim()
            if (cleaned.isEmpty() || hasNegatedSpeechPattern(cleaned)) continue
            for (m in SpeakerLexicon.SUBJECT_ACTION_BEAT_REGEX.findAll(cleaned)) {
                val verb = m.groupValues[2].lowercase(Locale.ROOT)
                if (verb in SpeakerLexicon.STATIVE_NON_SPEAKER_VERBS) continue
                val valid = NameLexicon.normalizeCandidateName(m.groupValues[1].trim()) ?: continue
                val canon = aliasLookup[NameLexicon.key(valid)] ?: valid
                if (!isSpeakerExcluded(canon, quote.excludedSpeakers, aliasLookup)) {
                    found.add(canon)
                }
            }
            for (m in SpeakerLexicon.POST_SUBJECT_VERB_REGEX.findAll(cleaned)) {
                val valid = NameLexicon.normalizeCandidateName(m.groupValues[1].trim()) ?: continue
                val canon = aliasLookup[NameLexicon.key(valid)] ?: valid
                if (!isSpeakerExcluded(canon, quote.excludedSpeakers, aliasLookup)) {
                    found.add(canon)
                }
            }
        }
        val distinct = found.distinctBy { NameLexicon.key(it) }
        return distinct.singleOrNull()
    }

    /** The action verb of the first `Name + verb` pair in [sentence], if there is one. */
    private fun openingBeatVerb(sentence: String): String? =
        SpeakerLexicon.SUBJECT_ACTION_BEAT_REGEX.find(sentence)?.groupValues?.getOrNull(2)
            ?.lowercase(Locale.ROOT)

    private fun firstSentence(text: String): String {
        val end = text.indexOfFirst { it in ".!?" }
        return if (end > 0) text.substring(0, end + 1) else text
    }

    private fun extractActiveSubjectFromSpan(span: String, aliasLookup: Map<String, String>): String? {
        val cleaned = span.trim()
        if (cleaned.isEmpty() || hasNegatedSpeechPattern(cleaned)) return null

        for (m in SpeakerLexicon.SUBJECT_ACTION_BEAT_REGEX.findAll(cleaned)) {
            val rawName = m.groupValues[1].trim()
            val verb = m.groupValues[2].lowercase(Locale.ROOT)
            if (verb in SpeakerLexicon.STATIVE_NON_SPEAKER_VERBS) continue
            val cleanName = NameLexicon.normalizeCandidateName(rawName) ?: continue
            return aliasLookup[NameLexicon.key(cleanName)] ?: cleanName
        }
        return null
    }

    private fun hasNegatedSpeechPattern(text: String): Boolean {
        val lower = text.lowercase(Locale.ROOT)
        return lower.contains("said nothing") ||
            lower.contains("remained silent") ||
            lower.contains("kept silent") ||
            lower.contains("didn't answer") ||
            lower.contains("did not answer") ||
            lower.contains("didn't reply") ||
            lower.contains("did not reply") ||
            lower.contains("without a word")
    }

    private fun detectActionBeatPronoun(preContext: String, postContext: String): String? {
        for (span in listOf(postContext, preContext)) {
            if (span.isBlank()) continue
            val m = SpeakerLexicon.PRONOUN_ACTION_BEAT_REGEX.find(span.trim()) ?: continue
            return m.groupValues[1].lowercase(Locale.ROOT)
        }
        return null
    }

    /**
     * Hobbs-style backward search: walk the current and preceding paragraphs (same scene only),
     * ignoring anything inside quotation marks, and return the nearest mention whose gender agrees
     * with the pronoun. Candidates inside the current paragraph are ordered by how close they are
     * to the tag, preferring mentions that come before it.
     */
    private fun resolveHobbsPronounAntecedent(
        quote: QuoteExtraction,
        requiredGender: Gender,
        allQuotes: List<QuoteExtraction>,
        paragraphs: List<ParagraphNode>,
        paragraphSceneIds: IntArray,
        paragraphMentionPositions: Array<List<Pair<String, Int>>>,
        aliasLookup: Map<String, String>,
        genderOf: (String) -> Gender
    ): String? {
        val sceneId = quote.sceneId
        val anchor = if (quote.tagAnchorPosition >= 0) quote.tagAnchorPosition else quote.fullParagraphText.length

        fun canonOf(name: String) = aliasLookup[NameLexicon.key(name)] ?: name

        fun allowed(name: String): Boolean = !isSpeakerExcluded(name, quote.excludedSpeakers, aliasLookup)

        fun strictlyMatches(name: String): Boolean =
            allowed(name) && genderOf(canonOf(name)) == requiredGender

        fun compatible(name: String): Boolean {
            if (!allowed(name)) return false
            val g = genderOf(canonOf(name))
            return g == requiredGender || g == Gender.UNKNOWN || g == Gender.NEUTRAL
        }

        for (offset in 0..MAX_LOOKBACK_PARAGRAPHS) {
            val pIdx = quote.paragraphIndex - offset
            if (pIdx < 0) break
            if (paragraphSceneIds[pIdx] != sceneId) break
            if (paragraphs[pIdx].isSceneBreak) break

            val mentions = paragraphMentionPositions.getOrNull(pIdx).orEmpty()
            val ordered: List<String> = if (offset == 0) {
                // Nearest preceding mention wins; failing that, the nearest one after the tag.
                mentions.sortedWith(
                    compareBy(
                        { if (it.second <= anchor) 0 else 1 },
                        { kotlin.math.abs(it.second - anchor) }
                    )
                ).map { it.first }
            } else {
                // Earlier paragraphs: read backwards, last mention first.
                mentions.asReversed().map { it.first }
            }

            val withSpeakers = ordered.toMutableList()
            allQuotes.filter { it.paragraphIndex == pIdx && it.quoteId < quote.quoteId && it.speaker != null }
                .asReversed()
                .forEach { withSpeakers.add(it.speaker!!) }

            withSpeakers.firstOrNull { strictlyMatches(it) }?.let { return canonOf(it) }
            if (offset <= 1) {
                withSpeakers.firstOrNull { compatible(it) }?.let { return canonOf(it) }
            }
        }
        return null
    }

    // ---------------------------------------------------------------------------------------
    // Shared helpers
    // ---------------------------------------------------------------------------------------

    fun isSpeakerExcluded(
        candidate: String,
        excludedSet: Set<String>,
        aliasLookup: Map<String, String>
    ): Boolean {
        if (excludedSet.isEmpty()) return false
        val candCanon = (aliasLookup[NameLexicon.key(candidate)] ?: candidate).lowercase(Locale.ROOT)
        val candStripped = NameLexicon.stripLeadingHonorific(candCanon).lowercase(Locale.ROOT)
        return excludedSet.any { ex ->
            val exCanon = (aliasLookup[NameLexicon.key(ex)] ?: ex).lowercase(Locale.ROOT)
            val exStripped = NameLexicon.stripLeadingHonorific(exCanon).lowercase(Locale.ROOT)
            exCanon == candCanon ||
                (candStripped.isNotEmpty() && exStripped == candStripped) ||
                candCanon.split(' ').contains(exStripped) ||
                exCanon.split(' ').contains(candStripped)
        }
    }

    private fun buildKnownNamesSet(
        evidenceMap: Map<String, CharacterEvidence>,
        aliasLookup: Map<String, String>
    ): Set<String> {
        val out = mutableSetOf<String>()
        evidenceMap.values.forEach { ev ->
            out.add(NameLexicon.key(ev.canonicalName))
            ev.aliases.forEach { out.add(NameLexicon.key(it)) }
        }
        aliasLookup.forEach { (k, v) ->
            out.add(NameLexicon.key(k))
            out.add(NameLexicon.key(v))
        }
        return out
    }

    fun canonicalizeQuoteSpeakers(quotes: List<QuoteExtraction>, aliasLookup: Map<String, String>) {
        for (q in quotes) {
            val sp = q.speaker ?: continue
            q.speaker = aliasLookup[NameLexicon.key(sp)] ?: sp
        }
    }

    /** Copies a resolved half of a split quote onto its partner, keeping the stronger evidence. */
    fun propagateSplitQuotePartners(quotes: List<QuoteExtraction>) {
        val byId = quotes.associateBy { it.quoteId }
        for (q in quotes) {
            val partnerId = q.splitPartnerQuoteId ?: continue
            val partner = byId[partnerId] ?: continue
            if (q.speaker != null && (partner.speaker == null || partner.confidence < q.confidence)) {
                partner.speaker = q.speaker
                partner.confidence = q.confidence
                partner.method = q.method
                partner.deliveryCue = q.deliveryCue
            } else if (partner.speaker != null && (q.speaker == null || q.confidence < partner.confidence)) {
                q.speaker = partner.speaker
                q.confidence = partner.confidence
                q.method = partner.method
                q.deliveryCue = partner.deliveryCue
            }
            if (q.isInnerThought || partner.isInnerThought) {
                q.isInnerThought = true
                partner.isInnerThought = true
            }
        }
    }

    private companion object {
        const val MAX_LOOKBACK_PARAGRAPHS = 4

        /** Characters that leave a sentence hanging, so the next quote continues it. */
        val TERMINAL_CONTINUATIONS = setOf<Char?>(',', '\u2026', '\u2014', '-')

        /** A full stop, question or exclamation followed by a new capitalised sentence. */
        val INTERNAL_SENTENCE_BREAK = Regex("""[.!?]\s+[A-Z\"\u201C]""")

        /** A reaction beat is short; anything longer is a new narrative beat, not an answer. */
        const val REACTION_PARAGRAPH_MAX_CHARS = 140

        val SELF_INTRO_REGEX = Regex(
            """\b(?:I\s+am|I'm|I\u2019m|my\s+name\s+is|call\s+me)\s+([A-Z][A-Za-z.'\u2019\-]{1,22}(?:\s+[A-Z][A-Za-z.'\u2019\-]{1,22})?)"""
        )

        val COLON_PRONOUN_ACTION_REGEX = Regex(
            """^(?:Then\s+|Still\s+)?(?i:(he|she|i))\s+(?:[a-z]+ly\s+)?(?i:([a-z]+ed|[a-z]+s))\b"""
        )

        val COLON_SUBJECT_ACTION_REGEX = Regex(
            """^(${SpeakerLexicon.NAME_PHRASE_PATTERN})\s+(?:[a-z]+ly\s+)?(?i:([a-z]+ed|[a-z]+s))\b"""
        )

        val COLON_BARE_NAME_REGEX = Regex("""^${SpeakerLexicon.NAME_PHRASE_PATTERN}$""")

        val NEXT_PARA_SPEECH_LEAD_REGEX = Regex(
            """^(?:As\s+|When\s+|While\s+|After\s+)?(${SpeakerLexicon.NAME_PHRASE_PATTERN})\s+(?:[a-z]+ly\s+)?(?i:(spoke|said|asked|replied|answered|whispered|muttered|murmured|shouted|called|added|continued|finished))\b"""
        )

        val NON_COLON_LABELS = setOf(
            "note", "warning", "system", "status", "chapter", "tip", "ps",
            "author", "translator", "editor", "notice", "prompt", "mission",
            "quest", "reward", "skill", "trait", "talent", "name", "age", "realm"
        )
    }
}
