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
        val aligned = if (sentences.isNotEmpty()) {
            XhtmlParagraphPreprocessor.fromReaderSentencesWithSceneBreaks(sentences, rawXhtml)
        } else {
            null
        }
        val paragraphs = if (aligned != null && aligned.paragraphs.isNotEmpty()) {
            aligned.paragraphs
        } else if (!rawXhtml.isNullOrBlank()) {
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
            commonWords = commonWords,
            sentenceSpansByParagraph = aligned?.sentenceSpansByParagraph
        )
    }

    /** Runs the whole five-pass pipeline over already-parsed [paragraphs]. */
    fun analyzeParagraphs(
        paragraphs: List<ParagraphNode>,
        sentences: List<ReaderSentence> = emptyList(),
        existingCast: List<CharacterProfile> = emptyList(),
        narrativeConfig: CastNarrativeConfig = CastNarrativeConfig(),
        ignoredNames: Set<String> = emptySet(),
        commonWords: Set<String> = emptySet(),
        sentenceSpansByParagraph: Map<Int, List<XhtmlParagraphPreprocessor.AlignedSentenceSpan>>? = null
    ): ChapterAttributionResult {
        val collector = CharacterEvidenceCollector()
        // Protect both canonical names and explicitly stored aliases from common-word pruning.
        val protectedKeys = buildSet {
            existingCast.forEach { profile ->
                add(NameLexicon.key(profile.canonicalName))
                profile.aliases.forEach { add(NameLexicon.key(it)) }
            }
        }
        val explicitAliasMap = buildUnambiguousExplicitAliasMap(existingCast)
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
                    mention.first.trim().split(' ').size >= 2 ||
                    NameLexicon.hasTitleToken(mention.first)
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
        // Uses immediate honorific/lexicon gender fallback when decisions are not yet available.
        var aliasLookup = rebuildAliasLookup(collector, classifier, emptyMap(), explicitAliasMap, mergeEvidence = false)

        // ---- Pass 1: explicit speech tags ----
        val quotes = extractor.extractQuotes(
            paragraphs = paragraphs,
            paragraphSceneIds = paragraphSceneIds,
            collector = collector,
            aliasLookupProvider = { aliasLookup },
            firstPersonName = firstPersonName
        )

        // ---- Pass 4 (preliminary): genders, so alias merging & the pronoun sieve know who "she" can be ----
        var decisions = classifier.classifyAll(collector.evidenceMap(), existingGenderMap, narrativeConfig)
        aliasLookup = rebuildAliasLookup(collector, classifier, decisions, explicitAliasMap, mergeEvidence = false)
        extractor.canonicalizeQuoteSpeakers(quotes, aliasLookup)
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
        auditAssignments(quotes, aliasLookup)

        // Anyone the decoder or a sieve named must exist in the table, or they would speak a line
        // and then be missing from the chapter's cast.
        for (q in quotes) {
            q.speaker?.let { collector.ensureKnown(it) }
        }

        // ---- Pass 4 (final) and Pass 5: genders and balanced alias merge (once!) ----
        decisions = classifier.classifyAll(collector.evidenceMap(), existingGenderMap, narrativeConfig)
        aliasLookup = rebuildAliasLookup(collector, classifier, decisions, explicitAliasMap, mergeEvidence = true)
        extractor.canonicalizeQuoteSpeakers(quotes, aliasLookup)
        for (q in quotes) {
            val sp = q.speaker ?: continue
            if (!q.isNonSpeech && q.method != AttributionMethod.EXPLICIT_REGEX &&
                extractor.isSpeakerExcluded(sp, q.excludedSpeakers, aliasLookup)
            ) {
                q.speaker = null
                q.confidence = 0f
                q.method = AttributionMethod.NARRATOR
            }
        }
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

        val effectiveSpans = sentenceSpansByParagraph ?: buildFallbackSpans(paragraphs, sentences)
        val (sentenceAssignments, quoteExports) = alignToReaderSentences(
            paragraphs = paragraphs,
            sentences = sentences,
            sentenceSpansByParagraph = effectiveSpans,
            quotes = quotes,
            aliasLookup = aliasLookup
        )

        return ChapterAttributionResult(
            segments = segments,
            sentenceSpeakers = sentenceAssignments,
            characters = finalProfiles,
            candidates = withReviewOnlyCandidates(cast.candidates, collector.reviewOnlyCandidates()),
            quotes = quoteExports
        )
    }

    /**
     * Builds an authoritative alias map from saved/imported cast profiles, omitting any alias
     * claimed by two different canonical characters so ambiguity never routes silently.
     */
    private fun buildUnambiguousExplicitAliasMap(
        existingCast: List<CharacterProfile>
    ): Map<String, String> {
        val owners = linkedMapOf<String, MutableSet<String>>()
        val canonicalByKey = linkedMapOf<String, String>()
        for (profile in existingCast) {
            val canon = profile.canonicalName.trim()
            if (canon.isEmpty() || canon.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)) continue
            val canonKey = NameLexicon.key(canon)
            canonicalByKey[canonKey] = canon
            owners.getOrPut(canonKey) { linkedSetOf() }.add(canonKey)
            for (alias in profile.aliases) {
                val aKey = NameLexicon.key(alias)
                if (aKey.isNotEmpty()) owners.getOrPut(aKey) { linkedSetOf() }.add(canonKey)
            }
        }
        val map = linkedMapOf<String, String>()
        for ((aliasKey, ownerSet) in owners) {
            if (ownerSet.size == 1) {
                val ownerKey = ownerSet.first()
                canonicalByKey[ownerKey]?.let { map[aliasKey] = it }
            }
        }
        return map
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
        classifier: BayesianGenderClassifier,
        decisions: Map<String, GenderDecision>,
        explicitAliasMap: Map<String, String>,
        mergeEvidence: Boolean
    ): Map<String, String> {
        val mutable = mutableMapOf<String, CharacterEvidence>()
        collector.evidenceMap().forEach { (k, v) -> mutable[k] = v }
        val built = classifier.buildAliasCanonicalMap(mutable, decisions, mergeEvidence = mergeEvidence)
            .toMutableMap()
        // Explicit cast aliases always win so imported/user-approved aliases never drift.
        explicitAliasMap.forEach { (aliasKey, canonName) ->
            built[aliasKey] = canonName
        }
        return built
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
            // Non-speech spans and inner thoughts never advance or flip spoken alternation.
            val ordered = sceneQuotes
                .filterNot { it.isNonSpeech || it.isInnerThought }
                .sortedBy { it.quoteId }
            if (ordered.isEmpty()) continue

            // Candidate pool: everyone who speaks, is named, or is addressed in this scene.
            val roster = linkedSetOf<String>()
            for (q in ordered) {
                q.speaker?.let { roster.add(canon(it)) }
                paragraphMentions.getOrNull(q.paragraphIndex).orEmpty().forEach { roster.add(canon(it.first)) }
                q.excludedSpeakers.forEach { roster.add(canon(it)) }
            }
            // Names in narration belong to the local scene even if they never occur in
            // the quote's own paragraph. Do not fill a one-person scene with people from
            // another scene just to make a two-speaker decoder.
            val sceneId = ordered.first().sceneId
            val spokenParagraphs = ordered.mapTo(hashSetOf()) { it.paragraphIndex }
            val thoughtOnlyParagraphs = sceneQuotes.filter { it.isInnerThought || it.isNonSpeech }
                .mapTo(hashSetOf()) { it.paragraphIndex } - spokenParagraphs
            for (pIdx in paragraphs.indices) {
                if (paragraphSceneIds[pIdx] == sceneId && !paragraphs[pIdx].isSceneBreak &&
                    pIdx !in thoughtOnlyParagraphs
                ) {
                    paragraphMentions[pIdx].forEach { roster.add(canon(it.first)) }
                }
            }
            if (roster.isEmpty() && ordered.any { it.rawTargetPronoun != null }) {
                allKnown.take(MAX_CANDIDATES).forEach { roster.add(it) }
            }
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
                    if (paragraphSceneIds[pIdx] != q.sceneId || pIdx in thoughtOnlyParagraphs) continue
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
                val prevIdx = q.paragraphIndex - 1
                val introduced = if (paragraphSceneIds.getOrNull(prevIdx) == q.sceneId && prevIdx !in thoughtOnlyParagraphs) {
                    paragraphMentions.getOrNull(prevIdx).orEmpty().map { canon(it.first) }
                } else emptyList()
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
                q.confidence = confidence.coerceIn(0f, 1f)
                q.method = AttributionMethod.VITERBI_HMM
            }
        }
    }

    /**
     * Post-decode vocative safety audit: only clears low-confidence decoder guesses that
     * violate hard vocative exclusion (never wipes valid turns just because a listener reacted).
     */
    private fun auditAssignments(
        quotes: List<QuoteExtraction>,
        aliasLookup: Map<String, String>
    ) {
        for (q in quotes) {
            if (q.isNonSpeech || q.method != AttributionMethod.VITERBI_HMM || q.confidence >= 0.70f) continue
            val assigned = q.speaker ?: continue
            if (extractor.isSpeakerExcluded(assigned, q.excludedSpeakers, aliasLookup)) {
                q.speaker = null
                q.confidence = 0f
                q.method = AttributionMethod.NARRATOR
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
        val quotesByParagraph = quotes.filterNot { it.isNonSpeech }.groupBy { it.paragraphIndex }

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

    private fun buildFallbackSpans(
        paragraphs: List<ParagraphNode>,
        sentences: List<ReaderSentence>
    ): Map<Int, List<XhtmlParagraphPreprocessor.AlignedSentenceSpan>> {
        if (sentences.isEmpty()) return emptyMap()
        val out = linkedMapOf<Int, List<XhtmlParagraphPreprocessor.AlignedSentenceSpan>>()
        val grouped = sentences.groupBy { it.paragraphIndex }
        val validParaIndices = paragraphs.filterNot { it.isSceneBreak }.map { it.index }.toSet()
        for ((pIdx, list) in grouped) {
            if (pIdx !in validParaIndices) continue
            val spans = mutableListOf<XhtmlParagraphPreprocessor.AlignedSentenceSpan>()
            var cursor = 0
            for (s in list.sortedBy { it.globalIndex }) {
                val clean = NameLexicon.foldForNames(ChapterScriptSupport.stripZeroWidthChars(s.text))
                val start = if (s.startInParagraph >= cursor) s.startInParagraph else cursor
                spans.add(XhtmlParagraphPreprocessor.AlignedSentenceSpan(s, start, start + clean.length))
                cursor = start + clean.length + 1
            }
            out[pIdx] = spans
        }
        return out
    }

    /**
     * Exact character-offset aligner between extracted quotes and reader sentences.
     *
     * - Pure single-speaker quote coverage (including multi-sentence quotes like `"1234. 567. 890"`)
     *   keeps every overlapping sentence locked to that exact speaker.
     * - Pure narration stays with `Narrator`.
     * - Any sentence mixing narration and dialogue — or containing two distinct speakers — is NOT
     *   assigned to the first speaker; it keeps its sentence ID, falls back safely to `Narrator`,
     *   and is flagged `isMixed = true` for review.
     */
    private fun alignToReaderSentences(
        paragraphs: List<ParagraphNode>,
        sentences: List<ReaderSentence>,
        sentenceSpansByParagraph: Map<Int, List<XhtmlParagraphPreprocessor.AlignedSentenceSpan>>,
        quotes: List<QuoteExtraction>,
        aliasLookup: Map<String, String>
    ): Pair<Map<Int, SentenceSpeakerAssignment>, List<QuoteExportEntry>> {
        val canon = { name: String -> aliasLookup[NameLexicon.key(name)] ?: name }
        val speechQuotes = quotes.filterNot { it.isNonSpeech }
        val quotesByRealPara = speechQuotes.groupBy { q ->
            paragraphs.getOrNull(q.paragraphIndex)?.index ?: -1
        }
        val quoteSentenceIndices = mutableMapOf<Int, MutableList<Int>>()
        val quoteIsMixed = mutableMapOf<Int, Boolean>()

        val assignments = linkedMapOf<Int, SentenceSpeakerAssignment>()
        for (sentence in sentences) {
            val paraSpans = sentenceSpansByParagraph[sentence.paragraphIndex].orEmpty()
            val span = paraSpans.firstOrNull { it.sentence.globalIndex == sentence.globalIndex }
            val paraQuotes = quotesByRealPara[sentence.paragraphIndex].orEmpty()

            if (span == null || paraQuotes.isEmpty()) {
                assignments[sentence.globalIndex] = SentenceSpeakerAssignment(
                    sentenceIndex = sentence.globalIndex,
                    speakerName = CharacterVoiceCatalog.NARRATOR_NAME
                )
                continue
            }

            val overlapping = paraQuotes.filter { q ->
                q.startOffset < span.endOffset && q.endOffset > span.startOffset
            }

            if (overlapping.isEmpty()) {
                assignments[sentence.globalIndex] = SentenceSpeakerAssignment(
                    sentenceIndex = sentence.globalIndex,
                    speakerName = CharacterVoiceCatalog.NARRATOR_NAME
                )
                continue
            }

            overlapping.forEach { q ->
                quoteSentenceIndices.getOrPut(q.quoteId) { mutableListOf() }.add(sentence.globalIndex)
            }

            val paraText = paragraphs.firstOrNull { !it.isSceneBreak && it.index == sentence.paragraphIndex }?.rawText.orEmpty()
            val hasNarrationOutsideQuotes = hasWordCharsOutsideRanges(
                text = paraText,
                spanStart = span.startOffset,
                spanEnd = span.endOffset,
                quoteRanges = overlapping.map { it.startOffset to it.endOffset }
            )
            val distinctSpeakers = overlapping.map { q ->
                q.speaker?.let { canon(it) } ?: CharacterVoiceCatalog.NARRATOR_NAME
            }.distinctBy { NameLexicon.key(it) }

            val isMixed = hasNarrationOutsideQuotes || distinctSpeakers.size > 1 || overlapping.size > 1
            if (isMixed) {
                overlapping.forEach { q -> quoteIsMixed[q.quoteId] = true }
                assignments[sentence.globalIndex] = SentenceSpeakerAssignment(
                    sentenceIndex = sentence.globalIndex,
                    speakerName = CharacterVoiceCatalog.NARRATOR_NAME,
                    deliveryCue = "",
                    source = com.example.tts.AssignmentSource.AUTO,
                    isMixed = true
                )
            } else {
                val chosen = overlapping.first()
                val speaker = chosen.speaker?.let { canon(it) } ?: CharacterVoiceCatalog.NARRATOR_NAME
                assignments[sentence.globalIndex] = SentenceSpeakerAssignment(
                    sentenceIndex = sentence.globalIndex,
                    speakerName = speaker,
                    deliveryCue = chosen.deliveryCue,
                    source = com.example.tts.AssignmentSource.AUTO,
                    isMixed = false
                )
            }
        }

        val quoteExports = speechQuotes.map { q ->
            val realParaIndex = paragraphs.getOrNull(q.paragraphIndex)?.index ?: q.paragraphIndex
            QuoteExportEntry(
                quoteId = q.quoteId,
                paragraphIndex = realParaIndex,
                quoteText = q.quoteText,
                preContext = q.preContext.takeLast(80),
                postContext = q.postContext.take(80),
                speaker = q.speaker?.let { canon(it) } ?: CharacterVoiceCatalog.NARRATOR_NAME,
                deliveryCue = q.deliveryCue,
                sentenceIndices = quoteSentenceIndices[q.quoteId].orEmpty().distinct().sorted(),
                isMixed = quoteIsMixed[q.quoteId] == true
            )
        }
        return assignments to quoteExports
    }

    private fun hasWordCharsOutsideRanges(
        text: String,
        spanStart: Int,
        spanEnd: Int,
        quoteRanges: List<Pair<Int, Int>>
    ): Boolean {
        if (text.isEmpty()) return false
        val safeStart = spanStart.coerceIn(0, text.length)
        val safeEnd = spanEnd.coerceIn(safeStart, text.length)
        for (i in safeStart until safeEnd) {
            val ch = text[i]
            if (!ch.isLetterOrDigit()) continue
            val insideAnyQuote = quoteRanges.any { (qs, qe) -> i in qs until qe }
            if (!insideAnyQuote) return true
        }
        return false
    }

    private companion object {
        /** Upper bound on the decoder's state space: the pool is capped, not the arithmetic. */
        const val MAX_CANDIDATES = 14
    }
}
