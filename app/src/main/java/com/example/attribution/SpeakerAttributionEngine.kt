package com.example.attribution

import com.example.epub.ReaderSentence
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.SentenceSpeakerAssignment
import java.util.Locale

/**
 * Self-contained, zero-LLM, deterministic EPUB speaker-attribution engine.
 *
 * The engine itself is only the conductor. Each pass lives in its own file so it can be read,
 * tested and changed without touching the others:
 *
 *  - [XhtmlParagraphPreprocessor] — XHTML DOM to ordered [ParagraphNode] blocks, scene breaks marked.
 *  - [CharacterEvidenceCollector] — name mentions, titles and distance-weighted pronoun evidence.
 *  - [DialogueSieveExtractor] — Pass 1 (explicit speech tags) and Pass 2 (vocative exclusion,
 *    subject-action beats, backward pronoun resolution).
 *  - [ViterbiSpeakerDecoder] — Pass 3, the scene-scoped sequence decoder.
 *  - [BayesianGenderClassifier] — Pass 4 (gender) and Pass 5 (alias clustering and the cast).
 *  - [CharacterCastJsonStore] — persistence of the cast between chapters.
 *
 * Everything is pure Kotlin over the chapter text: no network, no model files, no randomness, so the
 * same chapter always produces the same cast and the same speaker assignments.
 */
class SpeakerAttributionEngine {

    private val extractor = DialogueSieveExtractor()
    private val decoder = ViterbiSpeakerDecoder()
    private val classifier = BayesianGenderClassifier()

    /** Splits [rawXhtml] (or, failing that, [sentences]) into paragraphs and analyzes them. */
    fun analyzeChapter(
        rawXhtml: String?,
        sentences: List<ReaderSentence>,
        existingCast: List<CharacterProfile> = emptyList(),
        narrativeConfig: CastNarrativeConfig = CastNarrativeConfig(),
        /** Names the reader marked "Ignore in this book"; they are never added again. */
        ignoredNames: Set<String> = emptySet(),
        /**
         * Words this book also writes in lowercase. A candidate whose head is one of them is a
         * common noun wearing capitals, not a name. Empty for a single-chapter analysis, where
         * there is no book-wide evidence to draw on.
         */
        commonWords: Set<String> = emptySet()
    ): ChapterAttributionResult {
        val paragraphs = if (!rawXhtml.isNullOrBlank()) {
            val parsed = XhtmlParagraphPreprocessor.parseXhtml(rawXhtml)
            if (parsed.isNotEmpty()) parsed else XhtmlParagraphPreprocessor.fromSentences(sentences)
        } else {
            XhtmlParagraphPreprocessor.fromSentences(sentences)
        }
        return analyzeParagraphs(
            paragraphs = paragraphs,
            sentences = sentences,
            existingCast = existingCast,
            narrativeConfig = narrativeConfig,
            ignoredNames = ignoredNames,
            commonWords = commonWords
        )
    }

    /** Runs the whole five-pass pipeline over already-parsed [paragraphs]. */
    fun analyzeParagraphs(
        paragraphs: List<ParagraphNode>,
        sentences: List<ReaderSentence> = emptyList(),
        existingCast: List<CharacterProfile> = emptyList(),
        narrativeConfig: CastNarrativeConfig = CastNarrativeConfig(),
        ignoredNames: Set<String> = emptySet(),
        commonWords: Set<String> = emptySet()
    ): ChapterAttributionResult {
        val collector = CharacterEvidenceCollector()
        // A name the reader already owns is never dropped by the common-word test: their decision
        // outranks the book's statistics.
        val protectedKeys = existingCast.map { NameLexicon.key(it.canonicalName) }.toSet()
        val existingGenderMap = linkedMapOf<String, Pair<Gender, Float>>()

        // "Ignore in this book" is applied before anything is scanned, so an ignored name
        // never enters the candidate pool, never speaks, and never comes back.
        collector.ignoreNames(ignoredNames)

        // Cross-chapter cast: names, aliases, mention history and the genders already decided.
        collector.seedFromExistingCast(existingCast)
        for (profile in existingCast) {
            if (profile.gender != Gender.UNKNOWN && profile.gender != Gender.NEUTRAL) {
                existingGenderMap[NameLexicon.key(profile.canonicalName)] = profile.gender to profile.confidence
            }
        }

        val firstPersonName = NameLexicon.normalizeCandidateName(narrativeConfig.firstPersonProtagonistName)
        if (!firstPersonName.isNullOrBlank()) {
            collector.seedFirstPerson(firstPersonName, narrativeConfig.firstPersonProtagonistGender)
        }

        // Pre-scan: scene ids, and every narrative name mention with its offset.
        val paragraphSceneIds = IntArray(paragraphs.size)
        val paragraphMentions = Array(paragraphs.size) { emptyList<Pair<String, Int>>() }
        val lastMentionIndex = linkedMapOf<String, Int>()
        var currentScene = 0
        // Strong evidence is read for the whole chapter before any weak evidence is believed, so a
        // name that opens a sentence counts only because it also appears mid-sentence somewhere.
        val strongNames = HashSet<String>()
        val paragraphEvidence =
            arrayOfNulls<Pair<List<Pair<String, Int>>, List<Pair<String, Int>>>>(paragraphs.size)
        for (i in paragraphs.indices) {
            val p = paragraphs[i]
            if (p.isSceneBreak) {
                currentScene++
                paragraphSceneIds[i] = currentScene
                continue
            }
            paragraphSceneIds[i] = currentScene
            val evidence = collector.scanParagraphEvidence(p.rawText)
            paragraphEvidence[i] = evidence
            evidence.first.forEach { strongNames.add(NameLexicon.key(it.first)) }
        }
        for (i in paragraphs.indices) {
            val evidence = paragraphEvidence[i] ?: continue
            val p = paragraphs[i]
            // A sentence opening on a capital is weak evidence — "The road was long" — so a weak
            // mention is normally kept only when the same name also appears mid-sentence. That
            // rule is wrong for a phrase of two or more capitalised words: "Lin Feng" and
            // "Senior Sister Mei" open sentences constantly and are never just capitalisation.
            // Dropping them cost the alias merge its longest form and lost the honorific name
            // altogether.
            val mentions = (evidence.first + evidence.second.filter { mention ->
                NameLexicon.key(mention.first) in strongNames ||
                    mention.first.trim().split(' ').size >= 2
            })
                .sortedBy { it.second }
                .filterNot { mention ->
                    NameLexicon.key(mention.first) !in protectedKeys &&
                        NameLexicon.headIsCommonWord(mention.first, commonWords)
                }
            paragraphMentions[i] = mentions
            val namesHere = mentions.map { it.first }.distinct()
            namesHere.forEach { lastMentionIndex[NameLexicon.key(it)] = i }
            for (mention in mentions) {
                collector.registerName(mention.first, p.rawText, namesHere, i)
            }
        }

        // Consolidate aliases early so "Lin" and "Lin Feng" do not split the vote in Pass 1.
        var aliasLookup = classifier.buildAliasCanonicalMap(
            mutableMapOf<String, CharacterEvidence>().apply {
                collector.evidenceMap().forEach { (k, v) -> put(k, v) }
            },
            emptyMap()
        )

        // ---- Pass 1: explicit speech tags ----
        val quotes = extractor.extractQuotes(
            paragraphs = paragraphs,
            paragraphSceneIds = paragraphSceneIds,
            collector = collector,
            aliasLookupProvider = { aliasLookup },
            firstPersonName = firstPersonName
        )

        aliasLookup = rebuildAliasLookup(collector, classifier)
        extractor.canonicalizeQuoteSpeakers(quotes, aliasLookup)

        // ---- Pass 4 (preliminary): genders, so the pronoun sieve knows who "she" can be ----
        var decisions = classifier.classifyAll(collector.evidenceMap(), existingGenderMap, narrativeConfig)
        var genderOf: (String) -> Gender = { name ->
            decisions[NameLexicon.key(name)]?.gender ?: classifier.inferImmediateGender(name)
        }

        // ---- Pass 2: the deterministic sieves ----
        extractor.runSieves(
            quotes = quotes,
            paragraphs = paragraphs,
            paragraphSceneIds = paragraphSceneIds,
            paragraphMentionPositions = paragraphMentions,
            collector = collector,
            aliasLookup = aliasLookup,
            genderOf = genderOf
        )
        extractor.propagateSplitQuotePartners(quotes)

        // ---- Pass 3: scene-scoped sequence decoding ----
        runSequenceDecoder(
            quotes = quotes,
            paragraphs = paragraphs,
            paragraphSceneIds = paragraphSceneIds,
            paragraphMentions = paragraphMentions,
            lastMentionIndex = lastMentionIndex,
            collector = collector,
            aliasLookup = aliasLookup,
            genderOf = genderOf
        )
        extractor.propagateSplitQuotePartners(quotes)

        // Anyone the decoder or a sieve named must exist in the table, or they would speak a line
        // and then be missing from the chapter's cast.
        for (q in quotes) {
            q.speaker?.let { collector.ensureKnown(it) }
        }

        // ---- Pass 4 (final) and Pass 5: genders and the cast ----
        aliasLookup = rebuildAliasLookup(collector, classifier)
        extractor.canonicalizeQuoteSpeakers(quotes, aliasLookup)
        decisions = classifier.classifyAll(collector.evidenceMap(), existingGenderMap, narrativeConfig)
        genderOf = { name -> decisions[NameLexicon.key(name)]?.gender ?: classifier.inferImmediateGender(name) }

        val cast = classifier.buildMergedProfiles(
            evidenceMap = collector.evidenceMap(),
            aliasLookup = aliasLookup,
            decisions = decisions,
            quotes = quotes,
            existingCast = existingCast
        )
        val finalProfiles = cast.profiles
        val profileByName = finalProfiles.associateBy { NameLexicon.key(it.canonicalName) }

        // The cast is the authority on who may speak. Until this ran, the two were built
        // independently: a name the cast had just refused — a place, an adjective, a word that is
        // never used as a person — kept every line the decoder had given it, and the exported
        // audiobook had a voice for somebody the cast list did not contain. Anything outside the
        // cast is narration, which is what the reader would have heard anyway.
        silenceSpeakersOutsideTheCast(quotes, aliasLookup, finalProfiles)

        val segments = buildSegments(
            paragraphs = paragraphs,
            quotes = quotes,
            aliasLookup = aliasLookup,
            profileByName = profileByName,
            decisions = decisions,
            narrativeConfig = narrativeConfig
        )

        val sentenceAssignments = alignToReaderSentences(
            sentences = sentences,
            quotes = quotes,
            aliasLookup = aliasLookup
        )

        return ChapterAttributionResult(
            segments = segments,
            sentenceSpeakers = sentenceAssignments,
            characters = finalProfiles,
            candidates = withReviewOnlyCandidates(cast.candidates, collector.reviewOnlyCandidates())
        )
    }

    /**
     * Turns every quote held by somebody outside [cast] back into narration.
     *
     * A quote keeps its text and its place in the paragraph; only the voice is withdrawn, so the
     * sentence map and the read-along offsets are untouched. Confidence is zeroed with it: a line
     * that is no longer attributed to a character has no attribution to be confident about.
     */
    private fun silenceSpeakersOutsideTheCast(
        quotes: List<QuoteExtraction>,
        aliasLookup: Map<String, String>,
        cast: List<CharacterProfile>
    ) {
        if (quotes.isEmpty()) return
        val allowed = HashSet<String>(cast.size * 2)
        for (profile in cast) {
            allowed.add(NameLexicon.key(profile.canonicalName))
            profile.aliases.forEach { allowed.add(NameLexicon.key(it)) }
        }
        for (q in quotes) {
            val speaker = q.speaker ?: continue
            if (speaker.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)) continue
            val canon = aliasLookup[NameLexicon.key(speaker)] ?: speaker
            if (NameLexicon.key(canon) in allowed) continue
            q.speaker = null
            q.confidence = 0f
            q.method = AttributionMethod.NARRATOR
        }
    }

    /**
     * Adds the phrases the collector offered for review to the reconciler's own candidate list.
     *
     * They are appended, never merged into the cast: a review-only name has no evidence behind it,
     * so it cannot be given a line, a gender or a voice. One entry per name, and a name that made
     * the cast is left out.
     */
    private fun withReviewOnlyCandidates(
        reconciled: List<CastCandidate>,
        reviewOnly: List<CastCandidate>
    ): List<CastCandidate> {
        if (reviewOnly.isEmpty()) return reconciled
        val seen = reconciled.mapTo(HashSet()) { NameLexicon.key(it.canonicalName) }
        return reconciled + reviewOnly.filter { seen.add(NameLexicon.key(it.canonicalName)) }
    }

    private fun rebuildAliasLookup(
        collector: CharacterEvidenceCollector,
        classifier: BayesianGenderClassifier
    ): Map<String, String> {
        val mutable = mutableMapOf<String, CharacterEvidence>()
        collector.evidenceMap().forEach { (k, v) -> mutable[k] = v }
        return classifier.buildAliasCanonicalMap(mutable, emptyMap())
    }

    // -----------------------------------------------------------------------------------------
    // Pass 3 wiring
    // -----------------------------------------------------------------------------------------

    private fun runSequenceDecoder(
        quotes: List<QuoteExtraction>,
        paragraphs: List<ParagraphNode>,
        paragraphSceneIds: IntArray,
        paragraphMentions: Array<List<Pair<String, Int>>>,
        lastMentionIndex: Map<String, Int>,
        collector: CharacterEvidenceCollector,
        aliasLookup: Map<String, String>,
        genderOf: (String) -> Gender
    ) {
        if (quotes.isEmpty()) return
        val canon = { name: String -> aliasLookup[NameLexicon.key(name)] ?: name }
        val allKnown = collector.evidenceMap().values
            .map { canon(it.canonicalName) }
            .distinctBy { NameLexicon.key(it) }
            // When a scene has too few named participants to decode, the fallback pool should be
            // whoever was on stage most recently, not whoever the chapter mentions most.
            .sortedWith(
                compareByDescending<String> { lastMentionIndex[NameLexicon.key(it)] ?: -1 }
                    .thenByDescending { collector.evidenceFor(it)?.mentionCount ?: 0 }
            )

        for ((_, sceneQuotes) in quotes.groupBy { it.sceneId }) {
            if (sceneQuotes.isEmpty()) continue
            val ordered = sceneQuotes.sortedBy { it.quoteId }

            // Candidate pool: everyone who speaks, is named, or is addressed in this scene.
            val roster = linkedSetOf<String>()
            for (q in ordered) {
                q.speaker?.let { roster.add(canon(it)) }
                paragraphMentions.getOrNull(q.paragraphIndex).orEmpty().forEach { roster.add(canon(it.first)) }
                q.excludedSpeakers.forEach { roster.add(canon(it)) }
            }
            if (roster.size < 2) allKnown.take(MAX_CANDIDATES).forEach { roster.add(it) }
            val candidates = roster
                .filter { it.isNotBlank() && !it.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true) }
                .distinctBy { NameLexicon.key(it) }
                .sortedByDescending { name ->
                    paragraphMentions.count { mentions -> mentions.any { NameLexicon.key(it.first) == NameLexicon.key(name) } }
                }
                .take(MAX_CANDIDATES)
            if (candidates.isEmpty()) continue

            val turns = ordered.map { q ->
                val mentioned = paragraphMentions.getOrNull(q.paragraphIndex).orEmpty()
                    .map { canon(it.first) }
                    .distinctBy { NameLexicon.key(it) }
                val weights = mutableMapOf<String, Double>()
                for (delta in -2..2) {
                    val pIdx = q.paragraphIndex + delta
                    if (pIdx !in paragraphs.indices) continue
                    if (paragraphSceneIds[pIdx] != q.sceneId) continue
                    val decay = when (delta) {
                        0 -> 1.0
                        -1, 1 -> 0.4
                        else -> 0.2
                    }
                    paragraphMentions[pIdx].forEach { (name, _) ->
                        val key = NameLexicon.key(canon(name))
                        weights[key] = (weights[key] ?: 0.0) + decay
                    }
                }
                val introduced = paragraphMentions.getOrNull(q.paragraphIndex - 1).orEmpty()
                    .map { canon(it.first) }
                val addressedAdjacent = ordered
                    .filter { it.paragraphIndex != q.paragraphIndex && kotlin.math.abs(it.quoteId - q.quoteId) <= 1 }
                    .flatMap { other -> other.excludedSpeakers.map { canon(it) } }

                ViterbiSpeakerDecoder.Turn(
                    paragraphIndex = q.paragraphIndex,
                    lockedSpeaker = q.speaker?.let { canon(it) },
                    lockedConfidence = q.confidence,
                    excluded = q.excludedSpeakers.map { canon(it) }.toSet(),
                    mentionedNames = mentioned.toSet(),
                    mentionWeight = weights,
                    requiredGender = requiredGenderFor(q.rawTargetPronoun),
                    addressedInAdjacentTurn = addressedAdjacent.toSet(),
                    introducedInNarrative = introduced.toSet()
                )
            }

            val decoded = decoder.decode(candidates, turns, genderOf)
            for (i in ordered.indices) {
                val q = ordered[i]
                val speaker = decoded.speakers.getOrNull(i) ?: continue
                val confidence = decoded.confidences.getOrNull(i) ?: continue
                if (q.speaker != null && q.confidence >= 0.70f) continue
                if (extractor.isSpeakerExcluded(speaker, q.excludedSpeakers, aliasLookup)) continue
                q.speaker = speaker
                q.confidence = confidence.coerceAtLeast(0.55f)
                q.method = AttributionMethod.VITERBI_HMM
            }
        }
    }

    private fun requiredGenderFor(pronoun: String?): Gender? = when (pronoun?.lowercase(Locale.ROOT)) {
        "he", "him", "his" -> Gender.MALE
        "she", "her", "hers" -> Gender.FEMALE
        else -> null
    }

    // -----------------------------------------------------------------------------------------
    // Output assembly
    // -----------------------------------------------------------------------------------------

    /**
     * Emits one segment per narrative gap and one per quote, in reading order.
     *
     * The gap between two quotes belongs to the narration once. Emitting each quote's pre-context
     * and post-context separately would repeat that gap twice, which shows up in the exported
     * audiobook as a sentence read twice.
     */
    private fun buildSegments(
        paragraphs: List<ParagraphNode>,
        quotes: List<QuoteExtraction>,
        aliasLookup: Map<String, String>,
        profileByName: Map<String, CharacterProfile>,
        decisions: Map<String, GenderDecision>,
        narrativeConfig: CastNarrativeConfig
    ): List<DialogueSegment> {
        val segments = mutableListOf<DialogueSegment>()
        val quotesByParagraph = quotes.groupBy { it.paragraphIndex }

        fun narrationSegment(paragraphIndex: Int, text: String) {
            val trimmed = text.trim()
            if (trimmed.isEmpty()) return
            segments.add(
                DialogueSegment(
                    paragraphIndex = paragraphIndex,
                    quoteIndex = -1,
                    speaker = CharacterVoiceCatalog.NARRATOR_NAME,
                    gender = narrativeConfig.narratorGender,
                    confidence = 1.0f,
                    text = trimmed,
                    isDialogue = false,
                    method = AttributionMethod.NARRATOR
                )
            )
        }

        for (pIdx in paragraphs.indices) {
            val p = paragraphs[pIdx]
            if (p.isSceneBreak || p.rawText.isBlank()) continue
            val paragraphQuotes = quotesByParagraph[pIdx].orEmpty().sortedBy { it.startOffset }

            if (paragraphQuotes.isEmpty()) {
                narrationSegment(pIdx, p.rawText)
                continue
            }

            var cursor = 0
            for (q in paragraphQuotes) {
                val start = q.startOffset.coerceIn(cursor, p.rawText.length)
                if (start > cursor) narrationSegment(pIdx, p.rawText.substring(cursor, start))

                val resolvedSpeaker = q.speaker?.let { aliasLookup[NameLexicon.key(it)] ?: it }
                    ?: CharacterVoiceCatalog.NARRATOR_NAME
                val gender = when {
                    resolvedSpeaker.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true) ->
                        narrativeConfig.narratorGender
                    else -> profileByName[NameLexicon.key(resolvedSpeaker)]?.gender
                        ?: decisions[NameLexicon.key(resolvedSpeaker)]?.gender
                        ?: Gender.NEUTRAL
                }
                segments.add(
                    DialogueSegment(
                        paragraphIndex = q.paragraphIndex,
                        quoteIndex = q.quoteId,
                        speaker = resolvedSpeaker,
                        gender = gender,
                        confidence = q.confidence.coerceIn(0f, 1f),
                        text = q.quoteText,
                        isDialogue = true,
                        method = q.method
                    )
                )
                cursor = q.endOffset.coerceAtMost(p.rawText.length)
            }
            if (cursor < p.rawText.length) narrationSegment(pIdx, p.rawText.substring(cursor))
        }
        return segments
    }

    /**
     * Maps every reader sentence to a speaker, so the TTS layer can switch voices mid-paragraph.
     *
     * A sentence is attributed to a quote when it contains that quote's text (or the quote contains
     * the sentence, for a quote split across sentences); everything else is narration.
     */
    private fun alignToReaderSentences(
        sentences: List<ReaderSentence>,
        quotes: List<QuoteExtraction>,
        aliasLookup: Map<String, String>
    ): Map<Int, SentenceSpeakerAssignment> {
        if (sentences.isEmpty()) return emptyMap()
        val assignments = linkedMapOf<Int, SentenceSpeakerAssignment>()
        val quotesByParagraph = quotes.groupBy { it.paragraphIndex }

        for (sentence in sentences) {
            val text = sentence.text.trim()
            val paragraphQuotes = quotesByParagraph[sentence.paragraphIndex].orEmpty()

            var matched = paragraphQuotes.firstOrNull { q ->
                q.quoteText.isNotBlank() && (
                    text.contains(q.quoteText, ignoreCase = true) ||
                        q.quoteText.contains(DialogueText.stripOuterQuotes(text), ignoreCase = true) ||
                        DialogueText.tokenOverlapRatio(text, q.quoteText) >= 0.55f
                    )
            }

            // Paragraph numbering can differ between the raw XHTML and the reader's sentences, so
            // fall back to a chapter-wide search when the sentence clearly holds dialogue.
            if (matched == null && DialogueText.containsDialogueQuotes(text)) {
                val stripped = DialogueText.stripOuterQuotes(text)
                matched = quotes.firstOrNull { q ->
                    q.quoteText.isNotBlank() && (
                        text.contains(q.quoteText, ignoreCase = true) ||
                            (stripped.length >= 4 && q.quoteText.contains(stripped, ignoreCase = true)) ||
                            DialogueText.tokenOverlapRatio(stripped, q.quoteText) >= 0.65f
                        )
                }
            }

            val speaker = matched?.speaker?.let { aliasLookup[NameLexicon.key(it)] ?: it }
                ?: CharacterVoiceCatalog.NARRATOR_NAME

            assignments[sentence.globalIndex] = SentenceSpeakerAssignment(
                sentenceIndex = sentence.globalIndex,
                speakerName = speaker,
                deliveryCue = matched?.deliveryCue.orEmpty()
            )
        }
        return assignments
    }

    private companion object {
        /** Upper bound on the decoder's state space: the pool is capped, not the arithmetic. */
        const val MAX_CANDIDATES = 14
    }
}
