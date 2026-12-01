package com.example.attribution

import com.example.epub.ReaderSentence
import com.example.tts.CharacterVoiceCatalog
import com.example.tts.SentenceSpeakerAssignment
import java.util.Locale
import kotlin.math.exp
import kotlin.math.ln

/**
 * Self-contained, zero-LLM, deterministic 5-pass EPUB Speaker Attribution & Gender Assignment Engine.
 *
 * Pipeline:
 *  - Pre-processor: XHTML DOM -> ordered [ParagraphNode] blocks with scene-break detection (`***`, `---`, `<hr/>`).
 *  - Pass 1: Regex Dialogue & Split-Quote Extractor (`Verb + Subject` and `Subject + Verb` with `confidence = 1.0`).
 *  - Pass 2: BookNLP-Style Deterministic Sieve Corrector:
 *      - Sieve A: Vocative Exclusion Filter (hard constraint populating `excludedSpeakers`).
 *      - Sieve B: Paragraph-Adjacent Subject-Action Beat Sieve.
 *      - Sieve C: Backward Hobbs Pronoun Resolution Sieve (gender-compatible nearest antecedent).
 *  - Pass 3: Scene-scoped Viterbi HMM Sequence Decoder (backward & forward correction over untagged dialogue runs).
 *  - Pass 4: Bayesian Log-Odds Gender Classifier (pronouns, honorifics/titles including xianxia/fantasy, morphology/lexicon).
 *  - Pass 5: Cross-Chapter Cast Persistence & Alias Merging (`Lin` / `Lin Feng` / `Elder Lin`).
 */
class SpeakerAttributionEngine {

    private data class QuoteExtraction(
        val quoteId: Int,
        val paragraphIndex: Int,
        val sceneId: Int,
        val orderInParagraph: Int,
        val quoteText: String,
        val preContext: String,
        val postContext: String,
        val fullParagraphText: String,
        var speaker: String? = null,
        var rawTargetPronoun: String? = null,
        var deliveryCue: String = "",
        var confidence: Float = 0f,
        var method: AttributionMethod = AttributionMethod.NARRATOR,
        val excludedSpeakers: MutableSet<String> = linkedSetOf(),
        var splitPartnerQuoteId: Int? = null
    )

    private data class CharacterEvidence(
        val rawName: String,
        var canonicalName: String = rawName,
        val aliases: MutableSet<String> = linkedSetOf(rawName),
        var mentionCount: Int = 0,
        var malePronounHits: Int = 0,
        var femalePronounHits: Int = 0,
        var neutralPronounHits: Int = 0,
        val detectedTitles: MutableSet<String> = linkedSetOf()
    )

    fun analyzeChapter(
        rawXhtml: String?,
        sentences: List<ReaderSentence>,
        existingCast: List<CharacterProfile> = emptyList(),
        narrativeConfig: CastNarrativeConfig = CastNarrativeConfig()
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
            narrativeConfig = narrativeConfig
        )
    }

    fun analyzeParagraphs(
        paragraphs: List<ParagraphNode>,
        sentences: List<ReaderSentence> = emptyList(),
        existingCast: List<CharacterProfile> = emptyList(),
        narrativeConfig: CastNarrativeConfig = CastNarrativeConfig()
    ): ChapterAttributionResult {
        val evidenceMap = linkedMapOf<String, CharacterEvidence>()
        val existingGenderMap = linkedMapOf<String, Pair<Gender, Float>>()

        // Seed from persistent cross-chapter cast
        for (profile in existingCast) {
            val clean = normalizeCandidateName(profile.canonicalName) ?: continue
            if (clean.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true)) continue
            val key = clean.lowercase(Locale.ROOT)
            val ev = evidenceMap.getOrPut(key) {
                CharacterEvidence(rawName = clean, canonicalName = clean)
            }
            ev.mentionCount += profile.mentionCount.coerceAtLeast(1)
            profile.aliases.forEach { alias ->
                normalizeCandidateName(alias)?.let { ev.aliases.add(it) }
            }
            if (profile.gender != Gender.UNKNOWN && profile.gender != Gender.NEUTRAL) {
                existingGenderMap[key] = profile.gender to profile.confidence
                if (profile.gender == Gender.MALE) ev.malePronounHits += 3
                if (profile.gender == Gender.FEMALE) ev.femalePronounHits += 3
            }
        }

        // Seed optional first-person protagonist if configured
        val firstPersonName = normalizeCandidateName(narrativeConfig.firstPersonProtagonistName)
        if (!firstPersonName.isNullOrBlank()) {
            val key = firstPersonName.lowercase(Locale.ROOT)
            val ev = evidenceMap.getOrPut(key) {
                CharacterEvidence(rawName = firstPersonName, canonicalName = firstPersonName)
            }
            ev.mentionCount = (ev.mentionCount + 2).coerceAtLeast(2)
            if (narrativeConfig.firstPersonProtagonistGender == Gender.MALE) ev.malePronounHits += 4
            if (narrativeConfig.firstPersonProtagonistGender == Gender.FEMALE) ev.femalePronounHits += 4
        }

        // Pre-scan all paragraphs for candidate character mentions, titles, and pronoun co-occurrences
        val paragraphSceneIds = IntArray(paragraphs.size)
        val paragraphMentionedNames = Array<List<String>>(paragraphs.size) { emptyList() }
        var currentScene = 0
        for (i in paragraphs.indices) {
            val p = paragraphs[i]
            if (p.isSceneBreak) {
                currentScene++
                paragraphSceneIds[i] = currentScene
                continue
            }
            paragraphSceneIds[i] = currentScene
            val narrativeOnly = stripQuotedSpans(p.rawText)
            val foundNames = extractCandidateNamesFromNarrative(narrativeOnly)
            paragraphMentionedNames[i] = foundNames
            for (rawName in foundNames) {
                recordNameEvidence(rawName, narrativeOnly, evidenceMap, foundNames)
            }
        }

        // Initial alias consolidation before attribution so "Lin" and "Lin Feng" unify early
        var aliasLookup = buildAliasCanonicalMap(evidenceMap)

        // PASS 1: Regex Dialogue & Split-Quote Extractor
        val quotes = extractQuotesAndRunPass1(
            paragraphs = paragraphs,
            paragraphSceneIds = paragraphSceneIds,
            evidenceMap = evidenceMap,
            aliasLookupProvider = { aliasLookup },
            firstPersonName = firstPersonName
        )

        // Rebuild alias map after Pass 1 explicit speech-verb subject discovery
        aliasLookup = buildAliasCanonicalMap(evidenceMap)
        canonicalizeQuoteSpeakers(quotes, aliasLookup)

        // PASS 4 (preliminary gender scoring so Hobbs Pronoun Resolution in Pass 2 knows genders)
        var genderScores = computeBayesianGenders(evidenceMap, existingGenderMap, narrativeConfig)

        // PASS 2: Corrector Layer 1 — BookNLP-Style Deterministic Sieve Pipeline
        runPass2DeterministicSieves(
            quotes = quotes,
            paragraphs = paragraphs,
            paragraphSceneIds = paragraphSceneIds,
            paragraphMentionedNames = paragraphMentionedNames,
            evidenceMap = evidenceMap,
            aliasLookup = aliasLookup,
            genderScores = genderScores
        )

        // Propagate any newly resolved half of a split quote to its partner half
        propagateSplitQuotePartners(quotes)

        // PASS 3: Corrector Layer 2 — Scene-Scoped Viterbi HMM Sequence Decoder
        runPass3ViterbiDecoder(
            quotes = quotes,
            paragraphMentionedNames = paragraphMentionedNames,
            evidenceMap = evidenceMap,
            aliasLookup = aliasLookup
        )

        propagateSplitQuotePartners(quotes)

        // Finalize Pass 4 & Pass 5: Bayesian Log-Odds Gender Scoring + Cross-Chapter Cast & Alias Merging
        aliasLookup = buildAliasCanonicalMap(evidenceMap)
        canonicalizeQuoteSpeakers(quotes, aliasLookup)
        genderScores = computeBayesianGenders(evidenceMap, existingGenderMap, narrativeConfig)

        val finalProfiles = buildMergedCharacterProfiles(
            evidenceMap = evidenceMap,
            aliasLookup = aliasLookup,
            genderScores = genderScores,
            quotes = quotes,
            existingCast = existingCast
        )
        val profileByName = finalProfiles.associateBy { it.canonicalName.lowercase(Locale.ROOT) }

        // Build ordered segments (both narrative isDialogue=false and quoted dialogue isDialogue=true)
        val quotesByParagraph = quotes.groupBy { it.paragraphIndex }
        val allSegments = mutableListOf<DialogueSegment>()
        for (pIdx in paragraphs.indices) {
            val p = paragraphs[pIdx]
            if (p.isSceneBreak || p.rawText.isBlank()) continue
            val pQuotes = quotesByParagraph[pIdx].orEmpty()
            if (pQuotes.isEmpty()) {
                allSegments.add(
                    DialogueSegment(
                        paragraphIndex = pIdx,
                        quoteIndex = -1,
                        speaker = CharacterVoiceCatalog.NARRATOR_NAME,
                        gender = narrativeConfig.narratorGender,
                        confidence = 1.0f,
                        text = p.rawText.trim(),
                        isDialogue = false,
                        method = AttributionMethod.NARRATOR
                    )
                )
            } else {
                for (q in pQuotes) {
                    if (q.preContext.isNotBlank()) {
                        allSegments.add(
                            DialogueSegment(
                                paragraphIndex = pIdx,
                                quoteIndex = -1,
                                speaker = CharacterVoiceCatalog.NARRATOR_NAME,
                                gender = narrativeConfig.narratorGender,
                                confidence = 1.0f,
                                text = q.preContext,
                                isDialogue = false,
                                method = AttributionMethod.NARRATOR
                            )
                        )
                    }
                    val resolvedSpeaker = q.speaker?.let { sp ->
                        aliasLookup[sp.lowercase(Locale.ROOT)] ?: sp
                    } ?: CharacterVoiceCatalog.NARRATOR_NAME
                    val profile = profileByName[resolvedSpeaker.lowercase(Locale.ROOT)]
                    val resolvedGender = when {
                        resolvedSpeaker.equals(CharacterVoiceCatalog.NARRATOR_NAME, ignoreCase = true) ->
                            narrativeConfig.narratorGender
                        profile != null -> profile.gender
                        else -> genderScores[resolvedSpeaker.lowercase(Locale.ROOT)]?.first ?: Gender.NEUTRAL
                    }
                    allSegments.add(
                        DialogueSegment(
                            paragraphIndex = q.paragraphIndex,
                            quoteIndex = q.quoteId,
                            speaker = resolvedSpeaker,
                            gender = resolvedGender,
                            confidence = q.confidence.coerceIn(0f, 1f),
                            text = q.quoteText,
                            isDialogue = true,
                            method = q.method
                        )
                    )
                    if (q.postContext.isNotBlank()) {
                        allSegments.add(
                            DialogueSegment(
                                paragraphIndex = pIdx,
                                quoteIndex = -1,
                                speaker = CharacterVoiceCatalog.NARRATOR_NAME,
                                gender = narrativeConfig.narratorGender,
                                confidence = 1.0f,
                                text = q.postContext,
                                isDialogue = false,
                                method = AttributionMethod.NARRATOR
                            )
                        )
                    }
                }
            }
        }

        val sentenceAssignments = alignToReaderSentences(
            sentences = sentences,
            quotes = quotes,
            aliasLookup = aliasLookup
        )

        return ChapterAttributionResult(
            segments = allSegments,
            sentenceSpeakers = sentenceAssignments,
            characters = finalProfiles
        )
    }

    // =========================================================================================
    // PASS 1: REGEX DIALOGUE & SPLIT-QUOTE EXTRACTOR
    // =========================================================================================

    private fun extractQuotesAndRunPass1(
        paragraphs: List<ParagraphNode>,
        paragraphSceneIds: IntArray,
        evidenceMap: MutableMap<String, CharacterEvidence>,
        aliasLookupProvider: () -> Map<String, String>,
        firstPersonName: String?
    ): List<QuoteExtraction> {
        val quotes = mutableListOf<QuoteExtraction>()
        var nextQuoteId = 0

        for (pIdx in paragraphs.indices) {
            val p = paragraphs[pIdx]
            if (p.isSceneBreak || p.rawText.isBlank()) continue
            val text = p.rawText
            val spans = findQuotedRanges(text)
            if (spans.isEmpty()) continue

            val paraQuotes = mutableListOf<QuoteExtraction>()
            for (sIdx in spans.indices) {
                val (qStart, qEnd) = spans[sIdx]
                val prevEnd = if (sIdx > 0) spans[sIdx - 1].second else 0
                val nextStart = if (sIdx + 1 < spans.size) spans[sIdx + 1].first else text.length

                val preContext = text.substring(prevEnd, qStart).trim()
                val postContext = text.substring(qEnd, nextStart).trim()
                val quoteBody = text.substring(qStart + 1, (qEnd - 1).coerceAtLeast(qStart + 1)).trim()

                val q = QuoteExtraction(
                    quoteId = nextQuoteId++,
                    paragraphIndex = pIdx,
                    sceneId = paragraphSceneIds[pIdx],
                    orderInParagraph = sIdx,
                    quoteText = quoteBody,
                    preContext = preContext,
                    postContext = postContext,
                    fullParagraphText = text
                )

                // Check post-quote attribution first (e.g. "Wait," said Lin, "don't open that door.")
                val postMatch = matchExplicitAttribution(postContext, isPostQuote = true, firstPersonName = firstPersonName)
                val preMatch = matchExplicitAttribution(preContext, isPostQuote = false, firstPersonName = firstPersonName)

                val chosen = postMatch ?: preMatch
                if (chosen != null) {
                    if (chosen.speakerName != null) {
                        val canon = recordNameEvidence(chosen.speakerName, text, evidenceMap)
                        q.speaker = aliasLookupProvider()[canon.lowercase(Locale.ROOT)] ?: canon
                        q.confidence = 1.0f
                        q.method = chosen.method
                        q.deliveryCue = chosen.deliveryCue
                    } else if (chosen.pronoun != null) {
                        q.rawTargetPronoun = chosen.pronoun.lowercase(Locale.ROOT)
                        q.deliveryCue = chosen.deliveryCue
                    }
                }
                paraQuotes.add(q)
            }

            // Link multi-part split quotes in the same paragraph:
            // e.g. "Wait," said Lin, "don't open that door." -> both quote 0 and quote 1 belong to Lin.
            if (paraQuotes.size >= 2) {
                for (i in 0 until paraQuotes.size - 1) {
                    val first = paraQuotes[i]
                    val second = paraQuotes[i + 1]
                    val bridge = first.postContext.trim()
                    if (isSplitQuoteBridge(bridge, first.quoteText, second.quoteText)) {
                        first.splitPartnerQuoteId = second.quoteId
                        second.splitPartnerQuoteId = first.quoteId
                        if (first.speaker != null && second.speaker == null) {
                            second.speaker = first.speaker
                            second.confidence = first.confidence
                            second.method = first.method
                            second.deliveryCue = first.deliveryCue
                        } else if (second.speaker != null && first.speaker == null) {
                            first.speaker = second.speaker
                            first.confidence = second.confidence
                            first.method = second.method
                            first.deliveryCue = second.deliveryCue
                        }
                        if (first.rawTargetPronoun != null && second.rawTargetPronoun == null) {
                            second.rawTargetPronoun = first.rawTargetPronoun
                            second.deliveryCue = first.deliveryCue
                        } else if (second.rawTargetPronoun != null && first.rawTargetPronoun == null) {
                            first.rawTargetPronoun = second.rawTargetPronoun
                            first.deliveryCue = second.deliveryCue
                        }
                    }
                }
            }

            quotes.addAll(paraQuotes)
        }
        return quotes
    }

    private data class ExplicitMatch(
        val speakerName: String?,
        val pronoun: String?,
        val deliveryCue: String,
        val method: AttributionMethod
    )

    private fun matchExplicitAttribution(
        contextSpan: String,
        isPostQuote: Boolean,
        firstPersonName: String?
    ): ExplicitMatch? {
        if (contextSpan.isBlank()) return null
        val cleaned = contextSpan.trim()

        if (isPostQuote) {
            // 1. Post-quote Pronoun + SpeechVerb ("...," he said / she whispered / I replied)
            POST_PRONOUN_VERB_REGEX.find(cleaned)?.let { m ->
                val pron = m.groupValues[1].lowercase(Locale.ROOT)
                val verb = m.groupValues[2].lowercase(Locale.ROOT)
                if (pron == "i") {
                    val fp = firstPersonName?.takeIf { it.isNotBlank() } ?: "I"
                    return ExplicitMatch(fp, null, verb, AttributionMethod.FIRST_PERSON)
                }
                return ExplicitMatch(null, pron, verb, AttributionMethod.HOBBS_PRONOUN)
            }
            // 2. Post-quote SpeechVerb + Pronoun ("...," said he)
            POST_VERB_PRONOUN_REGEX.find(cleaned)?.let { m ->
                val verb = m.groupValues[1].lowercase(Locale.ROOT)
                val pron = m.groupValues[2].lowercase(Locale.ROOT)
                return ExplicitMatch(null, pron, verb, AttributionMethod.HOBBS_PRONOUN)
            }
            // 3. Post-quote Subject + SpeechVerb ("...," Elder Chen said)
            POST_SUBJECT_VERB_REGEX.find(cleaned)?.let { m ->
                val rawSubj = m.groupValues[1]
                val verb = m.groupValues[2].lowercase(Locale.ROOT)
                val validName = normalizeCandidateName(rawSubj)
                if (validName != null) {
                    return ExplicitMatch(validName, null, verb, AttributionMethod.EXPLICIT_REGEX)
                }
            }
            // 4. Post-quote SpeechVerb + Subject ("...," said Elder Chen)
            POST_VERB_SUBJECT_REGEX.find(cleaned)?.let { m ->
                val verb = m.groupValues[1].lowercase(Locale.ROOT)
                val rawSubj = m.groupValues[2]
                val validName = normalizeCandidateName(rawSubj)
                if (validName != null) {
                    return ExplicitMatch(validName, null, verb, AttributionMethod.EXPLICIT_REGEX)
                }
            }
        } else {
            // Pre-quote patterns (look near the end of preContext right before opening quote)
            // 1. Pre-quote Subject + SpeechVerb (Elder Chen said, "...")
            PRE_SUBJECT_VERB_REGEX.findAll(cleaned).lastOrNull()?.let { m ->
                val rawSubj = m.groupValues[1]
                val verb = m.groupValues[2].lowercase(Locale.ROOT)
                val validName = normalizeCandidateName(rawSubj)
                if (validName != null) {
                    return ExplicitMatch(validName, null, verb, AttributionMethod.EXPLICIT_REGEX)
                }
            }
            // 2. Pre-quote Pronoun + SpeechVerb (He said, "..." / She whispered: "...")
            PRE_PRONOUN_VERB_REGEX.findAll(cleaned).lastOrNull()?.let { m ->
                val pron = m.groupValues[1].lowercase(Locale.ROOT)
                val verb = m.groupValues[2].lowercase(Locale.ROOT)
                if (pron == "i") {
                    val fp = firstPersonName?.takeIf { it.isNotBlank() } ?: "I"
                    return ExplicitMatch(fp, null, verb, AttributionMethod.FIRST_PERSON)
                }
                return ExplicitMatch(null, pron, verb, AttributionMethod.HOBBS_PRONOUN)
            }
        }
        return null
    }

    private fun isSplitQuoteBridge(bridge: String, firstQuote: String, secondQuote: String): Boolean {
        if (bridge.isEmpty()) return false
        if (bridge.length > 95) return false
        // A split-quote bridge sits between two quotes in the same paragraph and usually contains
        // a speech tag or brief pause, or the second quote begins with a lowercase continuation.
        val secondStartsLower = secondQuote.firstOrNull()?.isLowerCase() == true
        val firstEndsComma = firstQuote.trimEnd().endsWith(",") || bridge.trimEnd().endsWith(",") || bridge.trimEnd().endsWith(".")
        return secondStartsLower || firstEndsComma
    }

    // =========================================================================================
    // PASS 2: BOOKNLP-STYLE DETERMINISTIC SIEVE PIPELINE
    // =========================================================================================

    private fun runPass2DeterministicSieves(
        quotes: List<QuoteExtraction>,
        paragraphs: List<ParagraphNode>,
        paragraphSceneIds: IntArray,
        paragraphMentionedNames: Array<List<String>>,
        evidenceMap: MutableMap<String, CharacterEvidence>,
        aliasLookup: Map<String, String>,
        genderScores: Map<String, Pair<Gender, Float>>
    ) {
        val knownNames = buildKnownNamesSet(evidenceMap, aliasLookup)

        // SIEVE A: Vocative Exclusion Filter (Hard Constraint on ALL quotes, even before Sieve B/C & Viterbi)
        for (q in quotes) {
            val vocatives = extractVocativeAddressees(q.quoteText, knownNames, aliasLookup)
            q.excludedSpeakers.addAll(vocatives)
            // If an earlier pass accidentally matched a vocative inside the quote, clear it
            val currentSpeaker = q.speaker
            if (currentSpeaker != null && isSpeakerExcluded(currentSpeaker, q.excludedSpeakers, aliasLookup)) {
                if (q.method != AttributionMethod.EXPLICIT_REGEX) {
                    q.speaker = null
                    q.confidence = 0f
                }
            }
        }

        // Propagate vocative exclusions across split-quote partners
        val quoteById = quotes.associateBy { it.quoteId }
        for (q in quotes) {
            val partner = q.splitPartnerQuoteId?.let { quoteById[it] } ?: continue
            q.excludedSpeakers.addAll(partner.excludedSpeakers)
            partner.excludedSpeakers.addAll(q.excludedSpeakers)
        }

        // SIEVE B: Paragraph-Adjacent Subject-Action Beat Sieve
        for (q in quotes) {
            if (q.speaker != null && q.confidence >= 0.85f) continue
            if (q.rawTargetPronoun != null) continue // Handled by Sieve C pronoun resolution

            val actionActor = findSubjectActionBeatSpeaker(
                quote = q,
                paragraphs = paragraphs,
                paragraphSceneIds = paragraphSceneIds,
                paragraphMentionedNames = paragraphMentionedNames,
                aliasLookup = aliasLookup
            )
            if (actionActor != null && !isSpeakerExcluded(actionActor, q.excludedSpeakers, aliasLookup)) {
                val canon = aliasLookup[actionActor.lowercase(Locale.ROOT)] ?: actionActor
                recordNameEvidence(canon, q.fullParagraphText, evidenceMap)
                q.speaker = canon
                q.confidence = 0.85f
                q.method = AttributionMethod.ACTION_BEAT
            }
        }

        // SIEVE C: Backward Hobbs Pronoun Resolution Sieve ("he said", "she whispered", or action pronoun)
        for (q in quotes) {
            if (q.speaker != null && q.confidence >= 0.72f) continue

            val targetPronoun = q.rawTargetPronoun ?: detectActionBeatPronoun(q.preContext, q.postContext)
            if (targetPronoun != null) {
                val requiredGender = when (targetPronoun.lowercase(Locale.ROOT)) {
                    "he", "him", "his" -> Gender.MALE
                    "she", "her", "hers" -> Gender.FEMALE
                    else -> null
                }
                if (requiredGender != null) {
                    val resolved = resolveHobbsPronounAntecedent(
                        quote = q,
                        requiredGender = requiredGender,
                        allQuotes = quotes,
                        paragraphs = paragraphs,
                        paragraphSceneIds = paragraphSceneIds,
                        paragraphMentionedNames = paragraphMentionedNames,
                        aliasLookup = aliasLookup,
                        genderScores = genderScores
                    )
                    if (resolved != null) {
                        q.speaker = resolved
                        q.confidence = 0.74f
                        q.method = AttributionMethod.HOBBS_PRONOUN
                    }
                }
            }
        }
    }

    private fun extractVocativeAddressees(
        quoteText: String,
        knownNames: Set<String>,
        aliasLookup: Map<String, String>
    ): Set<String> {
        val excluded = linkedSetOf<String>()
        if (quoteText.isBlank()) return excluded

        for (regex in VOCATIVE_REGEXES) {
            for (m in regex.findAll(quoteText)) {
                val rawCandidate = m.groupValues[1].trim()
                val clean = normalizeVocativeCandidate(rawCandidate, knownNames, aliasLookup) ?: continue
                val canon = aliasLookup[clean.lowercase(Locale.ROOT)] ?: clean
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
        val trimmed = raw.trim().trim(',', '.', '!', '?', ';', ':', '"', '\'', '\u201C', '\u201D')
        if (trimmed.isEmpty()) return null
        val lower = trimmed.lowercase(Locale.ROOT)
        if (lower in NON_NAME_WORDS || lower in VOCATIVE_GREETINGS) return null
        // Check if it directly matches a known character or title+name
        aliasLookup[lower]?.let { return it }
        if (lower in knownNames) return trimmed
        // Also accept any valid capitalized proper name in a clear vocative slot
        return normalizeCandidateName(trimmed)
    }

    private fun findSubjectActionBeatSpeaker(
        quote: QuoteExtraction,
        paragraphs: List<ParagraphNode>,
        paragraphSceneIds: IntArray,
        paragraphMentionedNames: Array<List<String>>,
        aliasLookup: Map<String, String>
    ): String? {
        // 1. Check same-paragraph preContext and postContext for an active subject + action verb
        for (span in listOf(quote.preContext, quote.postContext)) {
            if (span.isBlank()) continue
            val actor = extractActiveSubjectFromSpan(span, aliasLookup)
            if (actor != null) return actor
        }

        // 2. If same-paragraph narrative has a single unambiguous character name (and isn't passive/negated)
        val sameParaNames = paragraphMentionedNames.getOrNull(quote.paragraphIndex).orEmpty()
            .map { aliasLookup[it.lowercase(Locale.ROOT)] ?: it }
            .distinctBy { it.lowercase(Locale.ROOT) }
            .filterNot { isSpeakerExcluded(it, quote.excludedSpeakers, aliasLookup) }

        val narrativeOnly = stripQuotedSpans(quote.fullParagraphText)
        if (sameParaNames.size == 1 && !hasNegatedSpeechPattern(narrativeOnly)) {
            return sameParaNames.first()
        }

        return null
    }

    private fun extractActiveSubjectFromSpan(
        span: String,
        aliasLookup: Map<String, String>
    ): String? {
        val cleaned = span.trim()
        if (cleaned.isEmpty() || hasNegatedSpeechPattern(cleaned)) return null

        // Match "[Title? ProperName] [action verb]"
        for (m in SUBJECT_ACTION_BEAT_REGEX.findAll(cleaned)) {
            val rawName = m.groupValues[1].trim()
            val verb = m.groupValues[2].lowercase(Locale.ROOT)
            if (verb in STATIVE_NON_SPEAKER_VERBS) continue
            val cleanName = normalizeCandidateName(rawName) ?: continue
            return aliasLookup[cleanName.lowercase(Locale.ROOT)] ?: cleanName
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
            val m = PRONOUN_ACTION_BEAT_REGEX.find(span.trim()) ?: continue
            return m.groupValues[1].lowercase(Locale.ROOT)
        }
        return null
    }

    private fun resolveHobbsPronounAntecedent(
        quote: QuoteExtraction,
        requiredGender: Gender,
        allQuotes: List<QuoteExtraction>,
        paragraphs: List<ParagraphNode>,
        paragraphSceneIds: IntArray,
        paragraphMentionedNames: Array<List<String>>,
        aliasLookup: Map<String, String>,
        genderScores: Map<String, Pair<Gender, Float>>
    ): String? {
        val sceneId = quote.sceneId

        fun isCompatibleCandidate(name: String): Boolean {
            val canon = aliasLookup[name.lowercase(Locale.ROOT)] ?: name
            if (isSpeakerExcluded(canon, quote.excludedSpeakers, aliasLookup)) return false
            val g = genderScores[canon.lowercase(Locale.ROOT)]?.first
                ?: inferImmediateNameGender(canon)
            // Compatible if known to match requiredGender, or if only one candidate exists and isn't the opposite gender
            return g == requiredGender || (g == Gender.UNKNOWN || g == Gender.NEUTRAL)
        }

        fun isStrictlyMatchedGender(name: String): Boolean {
            val canon = aliasLookup[name.lowercase(Locale.ROOT)] ?: name
            if (isSpeakerExcluded(canon, quote.excludedSpeakers, aliasLookup)) return false
            val g = genderScores[canon.lowercase(Locale.ROOT)]?.first
                ?: inferImmediateNameGender(canon)
            return g == requiredGender
        }

        // Search current paragraph and up to 4 preceding paragraphs within the same scene
        val maxLookback = 4
        for (offset in 0..maxLookback) {
            val pIdx = quote.paragraphIndex - offset
            if (pIdx < 0) break
            if (paragraphSceneIds[pIdx] != sceneId) break
            if (paragraphs[pIdx].isSceneBreak) break

            val rawCandidates = mutableListOf<String>()
            if (offset == 0) {
                // First check preContext names before the quote
                rawCandidates.addAll(extractCandidateNamesFromNarrative(quote.preContext).asReversed())
            }
            rawCandidates.addAll(paragraphMentionedNames[pIdx].asReversed())

            // Also include any resolved speaker on a quote in that earlier paragraph
            allQuotes.filter { it.paragraphIndex == pIdx && it.quoteId < quote.quoteId && it.speaker != null }
                .asReversed()
                .forEach { prevQ -> prevQ.speaker?.let { rawCandidates.add(it) } }

            // Pass 1: Strict gender match
            for (cand in rawCandidates) {
                val canon = aliasLookup[cand.lowercase(Locale.ROOT)] ?: cand
                if (isStrictlyMatchedGender(canon)) {
                    return canon
                }
            }
            // Pass 2: Non-conflicting gender match if same or immediately previous paragraph
            if (offset <= 1) {
                for (cand in rawCandidates) {
                    val canon = aliasLookup[cand.lowercase(Locale.ROOT)] ?: cand
                    if (isCompatibleCandidate(canon)) {
                        return canon
                    }
                }
            }
        }
        return null
    }

    // =========================================================================================
    // PASS 3: SCENE-SCOPED VITERBI HMM SEQUENCE DECODER
    // =========================================================================================

    private fun runPass3ViterbiDecoder(
        quotes: List<QuoteExtraction>,
        paragraphMentionedNames: Array<List<String>>,
        evidenceMap: Map<String, CharacterEvidence>,
        aliasLookup: Map<String, String>
    ) {
        if (quotes.isEmpty()) return

        // Group quotes by sceneId so dialogue state never bleeds across scene breaks
        val quotesByScene = quotes.groupBy { it.sceneId }
        val allSceneKnownCharacters = evidenceMap.values
            .map { aliasLookup[it.canonicalName.lowercase(Locale.ROOT)] ?: it.canonicalName }
            .distinctBy { it.lowercase(Locale.ROOT) }

        for ((_, sceneQuotes) in quotesByScene) {
            if (sceneQuotes.isEmpty()) continue

            // Collect candidate speaker roster active in this scene
            val sceneRoster = linkedSetOf<String>()
            sceneQuotes.forEach { q ->
                q.speaker?.let { sceneRoster.add(aliasLookup[it.lowercase(Locale.ROOT)] ?: it) }
                paragraphMentionedNames.getOrNull(q.paragraphIndex).orEmpty().forEach { n ->
                    sceneRoster.add(aliasLookup[n.lowercase(Locale.ROOT)] ?: n)
                }
                q.excludedSpeakers.forEach { ex ->
                    val canon = aliasLookup[ex.lowercase(Locale.ROOT)] ?: ex
                    if (canon.isNotBlank()) sceneRoster.add(canon)
                }
            }
            if (sceneRoster.size < 2) {
                allSceneKnownCharacters.take(6).forEach { sceneRoster.add(it) }
            }
            val states = sceneRoster.toList()
            if (states.isEmpty()) continue

            val T = sceneQuotes.size
            val K = states.size
            val dp = Array(T) { DoubleArray(K) { Double.NEGATIVE_INFINITY } }
            val backptr = Array(T) { IntArray(K) { -1 } }

            // Local active conversational pair hint (top 2 recent speakers/mentions around index t)
            fun localSalienceBonus(t: Int, speaker: String): Double {
                var bonus = 0.0
                val q = sceneQuotes[t]
                // If speaker is addressed by vocative in the adjacent turn (t-1 or t+1), strong ping-pong cue!
                val prevQ = sceneQuotes.getOrNull(t - 1)
                val nextQ = sceneQuotes.getOrNull(t + 1)
                if (prevQ != null && isSpeakerExcluded(speaker, prevQ.excludedSpeakers, aliasLookup) &&
                    prevQ.paragraphIndex != q.paragraphIndex
                ) {
                    bonus += 1.45
                }
                if (nextQ != null && isSpeakerExcluded(speaker, nextQ.excludedSpeakers, aliasLookup) &&
                    nextQ.paragraphIndex != q.paragraphIndex
                ) {
                    bonus += 1.45
                }
                // Mentioned in the same paragraph
                val sameMentions = paragraphMentionedNames.getOrNull(q.paragraphIndex).orEmpty()
                    .map { aliasLookup[it.lowercase(Locale.ROOT)] ?: it }
                if (sameMentions.any { it.equals(speaker, ignoreCase = true) }) {
                    bonus += 0.9
                }
                // Recently mentioned within 2 paragraphs
                for (delta in -2..2) {
                    val pIdx = q.paragraphIndex + delta
                    val mentions = paragraphMentionedNames.getOrNull(pIdx).orEmpty()
                        .map { aliasLookup[it.lowercase(Locale.ROOT)] ?: it }
                    if (mentions.any { it.equals(speaker, ignoreCase = true) }) {
                        bonus += 0.25
                    }
                }
                return bonus
            }

            fun emissionLogProb(t: Int, stateIdx: Int): Double {
                val q = sceneQuotes[t]
                val candidate = states[stateIdx]

                // Hard constraint: vocative addressee in quote t can NEVER be the speaker of quote t
                if (isSpeakerExcluded(candidate, q.excludedSpeakers, aliasLookup)) {
                    return Double.NEGATIVE_INFINITY
                }

                val existingSpeaker = q.speaker
                if (existingSpeaker != null) {
                    if (existingSpeaker.equals(candidate, ignoreCase = true)) {
                        // Anchor or high-confidence sieve match
                        return if (q.confidence >= 0.99f) 50.0 else (q.confidence * 12.0)
                    } else {
                        // Conflict with anchor
                        return if (q.confidence >= 0.99f) Double.NEGATIVE_INFINITY else -8.0
                    }
                }

                return -0.5 + localSalienceBonus(t, candidate)
            }

            fun transitionLogProb(tFrom: Int, stateFrom: Int, tTo: Int, stateTo: Int): Double {
                val qFrom = sceneQuotes[tFrom]
                val qTo = sceneQuotes[tTo]
                val sameSpeaker = stateFrom == stateTo
                val sameParagraph = qFrom.paragraphIndex == qTo.paragraphIndex
                val paraGap = qTo.paragraphIndex - qFrom.paragraphIndex

                return when {
                    // Split or multi-quote inside the exact same paragraph strongly favors continuation (A -> A)
                    sameParagraph -> if (sameSpeaker) ln(0.88) else ln(0.12 / (K - 1).coerceAtLeast(1))
                    // Adjacent dialogue paragraphs (ping-pong turn-taking: P(A -> B) >> P(A -> A))
                    paraGap == 1 -> if (!sameSpeaker) ln(0.86) else ln(0.14)
                    // 1 intervening narrative paragraph
                    paraGap == 2 -> if (!sameSpeaker) ln(0.74) else ln(0.26)
                    // Larger narrative gap resets turn bias closer to uniform
                    else -> if (!sameSpeaker) ln(0.58) else ln(0.42)
                }
            }

            // Initialize t = 0
            for (k in 0 until K) {
                dp[0][k] = emissionLogProb(0, k)
            }

            // Forward Viterbi DP pass
            for (t in 1 until T) {
                for (curr in 0 until K) {
                    val emit = emissionLogProb(t, curr)
                    if (emit == Double.NEGATIVE_INFINITY) {
                        dp[t][curr] = Double.NEGATIVE_INFINITY
                        continue
                    }
                    var bestPrevScore = Double.NEGATIVE_INFINITY
                    var bestPrevIdx = -1
                    for (prev in 0 until K) {
                        val prevScore = dp[t - 1][prev]
                        if (prevScore == Double.NEGATIVE_INFINITY) continue
                        val trans = transitionLogProb(t - 1, prev, t, curr)
                        // Pairwise conversational continuity bonus: if quote t-2 was also `curr` in an A-B-A ping-pong
                        var turnInertia = 0.0
                        if (t >= 2 && curr != prev && backptr[t - 1][prev] == curr) {
                            turnInertia = 1.35
                        }
                        val score = prevScore + trans + turnInertia + emit
                        if (score > bestPrevScore) {
                            bestPrevScore = score
                            bestPrevIdx = prev
                        }
                    }
                    // Fallback if all previous states were unreachable
                    if (bestPrevIdx == -1) {
                        dp[t][curr] = emit
                    } else {
                        dp[t][curr] = bestPrevScore
                        backptr[t][curr] = bestPrevIdx
                    }
                }
            }

            // Backtrack optimal speaker path
            var bestLastState = -1
            var bestLastScore = Double.NEGATIVE_INFINITY
            for (k in 0 until K) {
                if (dp[T - 1][k] > bestLastScore) {
                    bestLastScore = dp[T - 1][k]
                    bestLastState = k
                }
            }
            if (bestLastState == -1) continue

            val optimalPath = IntArray(T)
            optimalPath[T - 1] = bestLastState
            for (t in T - 1 downTo 1) {
                val prev = backptr[t][optimalPath[t]]
                optimalPath[t - 1] = if (prev >= 0) prev else optimalPath[t]
            }

            for (t in 0 until T) {
                val q = sceneQuotes[t]
                if (q.speaker == null || q.confidence < 0.70f) {
                    val decodedSpeaker = states[optimalPath[t]]
                    if (!isSpeakerExcluded(decodedSpeaker, q.excludedSpeakers, aliasLookup)) {
                        q.speaker = decodedSpeaker
                        q.confidence = 0.68f
                        q.method = AttributionMethod.VITERBI_HMM
                    }
                }
            }
        }
    }

    // =========================================================================================
    // PASS 4: BAYESIAN LOG-ODDS GENDER SCORING
    // =========================================================================================

    private fun computeBayesianGenders(
        evidenceMap: Map<String, CharacterEvidence>,
        existingGenderMap: Map<String, Pair<Gender, Float>>,
        narrativeConfig: CastNarrativeConfig
    ): Map<String, Pair<Gender, Float>> {
        val result = linkedMapOf<String, Pair<Gender, Float>>()

        // First-person protagonist override
        val fpName = normalizeCandidateName(narrativeConfig.firstPersonProtagonistName)
        if (!fpName.isNullOrBlank() && narrativeConfig.firstPersonProtagonistGender != Gender.UNKNOWN) {
            result[fpName.lowercase(Locale.ROOT)] = narrativeConfig.firstPersonProtagonistGender to 0.99f
        }

        for ((key, ev) in evidenceMap) {
            if (key in result) continue

            // L(C) = L_prior + sum(w_i * x_i)
            // Positive log-odds = FEMALE, Negative log-odds = MALE
            var logOdds = 0.0

            // 1. Prior from cross-chapter cast
            existingGenderMap[key]?.let { (priorGender, priorConf) ->
                val weight = (priorConf.coerceIn(0.55f, 0.98f) * 3.0)
                if (priorGender == Gender.FEMALE) logOdds += weight
                if (priorGender == Gender.MALE) logOdds -= weight
            }

            // 2. Honorifics & Titles (English + Xianxia/Fantasy/Wuxia/Sci-Fi)
            val allSurfaceForms = (ev.aliases + ev.canonicalName + ev.detectedTitles).joinToString(" ")
            val lowerForms = allSurfaceForms.lowercase(Locale.ROOT)
            for (title in FEMALE_HONORIFICS) {
                if (containsWholeTerm(lowerForms, title)) {
                    logOdds += 3.4
                }
            }
            for (title in MALE_HONORIFICS) {
                if (containsWholeTerm(lowerForms, title)) {
                    logOdds -= 3.4
                }
            }

            // 3. Co-occurring Pronoun Evidence
            logOdds += ev.femalePronounHits * 1.15
            logOdds -= ev.malePronounHits * 1.15

            // 4. First-name Lexicon & Morphological Suffixes
            val givenName = extractGivenNameToken(ev.canonicalName).lowercase(Locale.ROOT)
            when {
                givenName in FEMALE_NAME_LEXICON -> logOdds += 2.4
                givenName in MALE_NAME_LEXICON -> logOdds -= 2.4
                givenName.endsWith("a") || givenName.endsWith("ia") || givenName.endsWith("na") ||
                    givenName.endsWith("elle") || givenName.endsWith("ette") || givenName.endsWith("lyn") -> {
                    logOdds += 0.95
                }
                givenName.endsWith("us") || givenName.endsWith("os") || givenName.endsWith("o") ||
                    givenName.endsWith("ric") || givenName.endsWith("ton") -> {
                    logOdds -= 0.75
                }
            }

            val pFemale = 1.0 / (1.0 + exp(-logOdds))
            val pMale = 1.0 - pFemale
            val (gender, confidence) = when {
                pFemale >= 0.62 -> Gender.FEMALE to pFemale.toFloat()
                pMale >= 0.62 -> Gender.MALE to pMale.toFloat()
                else -> Gender.NEUTRAL to maxOf(pFemale, pMale).toFloat()
            }
            result[key] = gender to confidence.coerceIn(0.5f, 0.99f)
        }
        return result
    }

    private fun inferImmediateNameGender(name: String): Gender {
        val lower = name.lowercase(Locale.ROOT)
        if (FEMALE_HONORIFICS.any { containsWholeTerm(lower, it) }) return Gender.FEMALE
        if (MALE_HONORIFICS.any { containsWholeTerm(lower, it) }) return Gender.MALE
        val given = extractGivenNameToken(name).lowercase(Locale.ROOT)
        if (given in FEMALE_NAME_LEXICON) return Gender.FEMALE
        if (given in MALE_NAME_LEXICON) return Gender.MALE
        if (given.endsWith("a") || given.endsWith("ia") || given.endsWith("elle")) return Gender.FEMALE
        if (given.endsWith("us") || given.endsWith("os")) return Gender.MALE
        return Gender.UNKNOWN
    }

    // =========================================================================================
    // PASS 5: CROSS-CHAPTER CAST PERSISTENCE & ALIAS MERGING
    // =========================================================================================

    private fun buildAliasCanonicalMap(
        evidenceMap: MutableMap<String, CharacterEvidence>
    ): Map<String, String> {
        val entries = evidenceMap.values.toList()
        val aliasToCanon = linkedMapOf<String, String>()

        // Strip leading honorifics to find core name roots (e.g. "Elder Lin", "Lin Feng", "Lin")
        data class NameDecomp(
            val original: String,
            val stripped: String,
            val tokens: List<String>,
            val hasHonorific: Boolean,
            val mentionCount: Int
        )

        val decomps = entries.map { ev ->
            val stripped = stripLeadingHonorific(ev.canonicalName)
            val tokens = stripped.split(Regex("\\s+")).filter { it.isNotBlank() }
            NameDecomp(
                original = ev.canonicalName,
                stripped = stripped,
                tokens = tokens,
                hasHonorific = !stripped.equals(ev.canonicalName, ignoreCase = true),
                mentionCount = ev.mentionCount
            )
        }

        // Prefer full multi-token proper names (e.g. "Lin Feng") or high-frequency canonical names
        val sortedCanonicalCandidates = decomps.sortedWith(
            compareByDescending<NameDecomp> { !it.hasHonorific && it.tokens.size >= 2 }
                .thenByDescending { it.tokens.size }
                .thenByDescending { it.mentionCount }
                .thenByDescending { it.original.length }
        )

        val parentMap = linkedMapOf<String, String>()
        for (cand in decomps) {
            val candKey = cand.original.lowercase(Locale.ROOT)
            if (candKey in parentMap) continue

            // Look for a fuller canonical name that shares the primary name token
            val match = sortedCanonicalCandidates.firstOrNull { target ->
                if (target.original.equals(cand.original, ignoreCase = true)) return@firstOrNull false
                val candStripped = cand.stripped.lowercase(Locale.ROOT)
                val targetStripped = target.stripped.lowercase(Locale.ROOT)
                if (candStripped.isEmpty() || targetStripped.isEmpty()) return@firstOrNull false

                // Case 1: Exact stripped match ("Elder Lin" -> "Lin" or "Lin Feng")
                if (candStripped == targetStripped) return@firstOrNull true

                // Case 2: Single-token name ("Lin") matching first or last token of multi-token name ("Lin Feng")
                if (cand.tokens.size == 1 && target.tokens.size >= 2) {
                    val single = cand.tokens.first().lowercase(Locale.ROOT)
                    target.tokens.first().lowercase(Locale.ROOT) == single ||
                        target.tokens.last().lowercase(Locale.ROOT) == single
                } else {
                    false
                }
            }

            val resolvedCanon = match?.original ?: cand.original
            parentMap[candKey] = resolvedCanon
        }

        // Chase transitive parent pointers
        fun findRoot(name: String): String {
            var curr = name
            val visited = mutableSetOf<String>()
            while (true) {
                val key = curr.lowercase(Locale.ROOT)
                if (!visited.add(key)) break
                val next = parentMap[key] ?: break
                if (next.equals(curr, ignoreCase = true)) break
                curr = next
            }
            return curr
        }

        for (ev in entries) {
            val root = findRoot(ev.canonicalName)
            val rootKey = root.lowercase(Locale.ROOT)
            aliasToCanon[ev.canonicalName.lowercase(Locale.ROOT)] = root
            ev.aliases.forEach { al ->
                aliasToCanon[al.lowercase(Locale.ROOT)] = root
            }
            val targetEv = evidenceMap[rootKey]
            if (targetEv != null && !targetEv.canonicalName.equals(ev.canonicalName, ignoreCase = true)) {
                targetEv.aliases.add(ev.canonicalName)
                targetEv.aliases.addAll(ev.aliases)
                targetEv.malePronounHits += ev.malePronounHits
                targetEv.femalePronounHits += ev.femalePronounHits
                targetEv.detectedTitles.addAll(ev.detectedTitles)
            }
        }

        return aliasToCanon
    }

    private fun buildMergedCharacterProfiles(
        evidenceMap: Map<String, CharacterEvidence>,
        aliasLookup: Map<String, String>,
        genderScores: Map<String, Pair<Gender, Float>>,
        quotes: List<QuoteExtraction>,
        existingCast: List<CharacterProfile>
    ): List<CharacterProfile> {
        val existingByName = existingCast.associateBy { it.canonicalName.lowercase(Locale.ROOT) }
        val speakingCounts = quotes.mapNotNull { it.speaker }
            .groupingBy { (aliasLookup[it.lowercase(Locale.ROOT)] ?: it).lowercase(Locale.ROOT) }
            .eachCount()

        val groupedByCanon = linkedMapOf<String, MutableList<CharacterEvidence>>()
        for (ev in evidenceMap.values) {
            val canon = aliasLookup[ev.canonicalName.lowercase(Locale.ROOT)] ?: ev.canonicalName
            groupedByCanon.getOrPut(canon.lowercase(Locale.ROOT)) { mutableListOf() }.add(ev)
        }

        val profiles = mutableListOf<CharacterProfile>()
        for ((canonKey, group) in groupedByCanon) {
            if (canonKey == CharacterVoiceCatalog.NARRATOR_NAME.lowercase(Locale.ROOT)) continue
            val primaryName = group.firstOrNull { it.canonicalName.lowercase(Locale.ROOT) == canonKey }?.canonicalName
                ?: group.first().canonicalName
            val allAliases = group.flatMap { it.aliases + it.canonicalName }
                .map { it.trim() }
                .filter { it.isNotEmpty() && !it.equals(primaryName, ignoreCase = true) }
                .distinctBy { it.lowercase(Locale.ROOT) }
            val mentions = group.sumOf { it.mentionCount } + (speakingCounts[canonKey] ?: 0)
            val spokeInChapter = (speakingCounts[canonKey] ?: 0) > 0
            val wasInExistingCast = canonKey in existingByName

            // Include characters who spoke or were mentioned at least twice or already exist in cast
            if (!spokeInChapter && mentions < 2 && !wasInExistingCast) continue

            val (gender, conf) = genderScores[canonKey] ?: (Gender.NEUTRAL to 0.5f)
            val existing = existingByName[canonKey]
            val titles = group.flatMap { it.detectedTitles }.distinct()
            val archetype = existing?.archetype?.takeIf { it.isNotBlank() }
                ?: when {
                    titles.isNotEmpty() -> "${titles.first()} • ${if (spokeInChapter) "Speaking character" else "Story character"}"
                    spokeInChapter -> "Speaking character"
                    else -> "Story character"
                }

            profiles.add(
                CharacterProfile(
                    canonicalName = primaryName,
                    aliases = (existing?.aliases.orEmpty() + allAliases).distinctBy { it.lowercase(Locale.ROOT) },
                    gender = gender,
                    confidence = conf,
                    mentionCount = mentions.coerceAtLeast(1),
                    archetype = archetype,
                    assignedVoiceId = existing?.assignedVoiceId.orEmpty(),
                    assignedEnginePackage = existing?.assignedEnginePackage.orEmpty(),
                    assignedLocaleTag = existing?.assignedLocaleTag.orEmpty(),
                    colorHex = existing?.colorHex.orEmpty()
                )
            )
        }

        return profiles.sortedWith(
            compareByDescending<CharacterProfile> { speakingCounts[it.canonicalName.lowercase(Locale.ROOT)] ?: 0 }
                .thenByDescending { it.mentionCount }
                .thenBy { it.canonicalName.lowercase(Locale.ROOT) }
        )
    }

    // =========================================================================================
    // ALIGNMENT TO EPUB READER SENTENCES
    // =========================================================================================

    private fun alignToReaderSentences(
        sentences: List<ReaderSentence>,
        quotes: List<QuoteExtraction>,
        aliasLookup: Map<String, String>
    ): Map<Int, SentenceSpeakerAssignment> {
        if (sentences.isEmpty()) return emptyMap()
        val assignments = linkedMapOf<Int, SentenceSpeakerAssignment>()
        val quotesByParagraph = quotes.groupBy { it.paragraphIndex }

        for (sentence in sentences) {
            val sText = sentence.text.trim()
            val hasQuoteChars = containsDialogueQuotes(sText)
            val paraQuotes = quotesByParagraph[sentence.paragraphIndex].orEmpty()

            var matchedQuote: QuoteExtraction? = null
            if (paraQuotes.isNotEmpty()) {
                matchedQuote = paraQuotes.firstOrNull { q ->
                    q.quoteText.isNotBlank() && (
                        sText.contains(q.quoteText, ignoreCase = true) ||
                            q.quoteText.contains(stripOuterQuotes(sText), ignoreCase = true) ||
                            tokenOverlapRatio(sText, q.quoteText) >= 0.55f
                        )
                }
            }
            if (matchedQuote == null && hasQuoteChars) {
                // Global fallback search across all quotes if paragraph numbering differed between raw XHTML and Jsoup
                val strippedSentence = stripOuterQuotes(sText)
                matchedQuote = quotes.firstOrNull { q ->
                    q.quoteText.isNotBlank() && (
                        sText.contains(q.quoteText, ignoreCase = true) ||
                            (strippedSentence.length >= 4 && q.quoteText.contains(strippedSentence, ignoreCase = true)) ||
                            tokenOverlapRatio(strippedSentence, q.quoteText) >= 0.65f
                        )
                }
            }

            val speaker = if (matchedQuote != null && matchedQuote.speaker != null) {
                val raw = matchedQuote.speaker!!
                aliasLookup[raw.lowercase(Locale.ROOT)] ?: raw
            } else {
                CharacterVoiceCatalog.NARRATOR_NAME
            }
            val cue = matchedQuote?.deliveryCue.orEmpty()

            assignments[sentence.globalIndex] = SentenceSpeakerAssignment(
                sentenceIndex = sentence.globalIndex,
                speakerName = speaker,
                deliveryCue = cue
            )
        }
        return assignments
    }

    // =========================================================================================
    // HELPERS & REGEX DEFINITIONS
    // =========================================================================================

    private fun canonicalizeQuoteSpeakers(
        quotes: List<QuoteExtraction>,
        aliasLookup: Map<String, String>
    ) {
        for (q in quotes) {
            val sp = q.speaker ?: continue
            q.speaker = aliasLookup[sp.lowercase(Locale.ROOT)] ?: sp
        }
    }

    private fun propagateSplitQuotePartners(quotes: List<QuoteExtraction>) {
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
        }
    }

    private fun isSpeakerExcluded(
        candidate: String,
        excludedSet: Set<String>,
        aliasLookup: Map<String, String>
    ): Boolean {
        if (excludedSet.isEmpty()) return false
        val candCanon = (aliasLookup[candidate.lowercase(Locale.ROOT)] ?: candidate).lowercase(Locale.ROOT)
        val candStripped = stripLeadingHonorific(candCanon).lowercase(Locale.ROOT)
        return excludedSet.any { ex ->
            val exCanon = (aliasLookup[ex.lowercase(Locale.ROOT)] ?: ex).lowercase(Locale.ROOT)
            val exStripped = stripLeadingHonorific(exCanon).lowercase(Locale.ROOT)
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
            out.add(ev.canonicalName.lowercase(Locale.ROOT))
            ev.aliases.forEach { out.add(it.lowercase(Locale.ROOT)) }
        }
        aliasLookup.forEach { (k, v) ->
            out.add(k.lowercase(Locale.ROOT))
            out.add(v.lowercase(Locale.ROOT))
        }
        return out
    }

    private fun findQuotedRanges(text: String): List<Pair<Int, Int>> {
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
                    // Unclosed quote to end of paragraph
                    if (n - i > 2) ranges.add(i to n)
                    break
                }
            } else {
                i++
            }
        }
        return ranges
    }

    private fun stripQuotedSpans(text: String): String {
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

    private fun extractCandidateNamesFromNarrative(narrativeText: String): List<String> {
        if (narrativeText.isBlank()) return emptyList()
        val results = mutableListOf<String>()
        for (m in CANDIDATE_PROPER_NAME_REGEX.findAll(narrativeText)) {
            val raw = m.groupValues[1]
            val clean = normalizeCandidateName(raw) ?: continue
            // A capital letter at the start of a sentence says nothing about a name: "Along
            // the road", "Gates of the city", "Hero of the age" all begin with a capital and
            // none of them is a character. A single word is only a name candidate when it is
            // capitalised mid-sentence; a multi-word phrase is fine either way, because the
            // second capital is evidence on its own.
            if (clean.split(' ').size == 1 && startsSentence(narrativeText, m.range.first)) continue
            results.add(clean)
        }
        return results
    }

    /** True when [index] is the first non-space character of the text or follows a sentence end. */
    private fun startsSentence(text: String, index: Int): Boolean {
        var i = index - 1
        while (i >= 0 && text[i].isWhitespace()) i--
        if (i < 0) return true
        return text[i] in ".!?\u2026" || text[i] == '\n'
    }

    private fun recordNameEvidence(
        rawName: String,
        contextSentenceOrParagraph: String,
        evidenceMap: MutableMap<String, CharacterEvidence>,
        allNamesInParagraph: List<String> = emptyList()
    ): String {
        val clean = normalizeCandidateName(rawName) ?: return rawName.trim()
        val key = clean.lowercase(Locale.ROOT)
        val ev = evidenceMap.getOrPut(key) {
            CharacterEvidence(rawName = clean, canonicalName = clean)
        }
        ev.mentionCount++
        extractLeadingHonorific(clean)?.let { ev.detectedTitles.add(it) }

        // Distance-decayed & nearest-antecedent pronoun co-occurrence outside quotes (±200 chars)
        val narrative = stripQuotedSpans(contextSentenceOrParagraph).lowercase(Locale.ROOT)
        val peerNames = (allNamesInParagraph + clean)
            .mapNotNull { normalizeCandidateName(it)?.lowercase(Locale.ROOT) }
            .distinct()

        // Locate all character name positions in this narrative span
        val nameOccurrences = mutableListOf<Pair<String, Int>>()
        for (pName in peerNames) {
            var idx = narrative.indexOf(pName)
            while (idx >= 0) {
                nameOccurrences.add(pName to idx)
                idx = narrative.indexOf(pName, idx + pName.length)
            }
        }

        fun isNearestAntecedentForPronoun(pronounPos: Int): Boolean {
            if (peerNames.size <= 1 || nameOccurrences.isEmpty()) return true
            // Prefer the nearest preceding character mention before the pronoun;
            // if none precedes it, fall back to the nearest following mention within 200 chars.
            val preceding = nameOccurrences.filter { it.second <= pronounPos }
            val winner = if (preceding.isNotEmpty()) {
                preceding.maxByOrNull { it.second }?.first
            } else {
                nameOccurrences.minByOrNull { kotlin.math.abs(it.second - pronounPos) }?.first
            }
            return winner == key
        }

        var maleHits = 0
        for (m in MALE_PRONOUN_TOKEN_REGEX.findAll(narrative)) {
            val pos = m.range.first
            val myNearestDist = nameOccurrences
                .filter { it.first == key }
                .minOfOrNull { kotlin.math.abs(pos - it.second) } ?: 0
            if (myNearestDist <= 200 && isNearestAntecedentForPronoun(pos)) {
                maleHits++
            }
        }
        var femaleHits = 0
        for (m in FEMALE_PRONOUN_TOKEN_REGEX.findAll(narrative)) {
            val pos = m.range.first
            val myNearestDist = nameOccurrences
                .filter { it.first == key }
                .minOfOrNull { kotlin.math.abs(pos - it.second) } ?: 0
            if (myNearestDist <= 200 && isNearestAntecedentForPronoun(pos)) {
                femaleHits++
            }
        }

        if (maleHits > 0 && femaleHits == 0) {
            ev.malePronounHits += maleHits.coerceAtMost(3)
        } else if (femaleHits > 0 && maleHits == 0) {
            ev.femalePronounHits += femaleHits.coerceAtMost(3)
        }
        return ev.canonicalName
    }

    private fun normalizeCandidateName(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val collapsed = raw.replace(Regex("\\s+"), " ")
            .trim()
            .trim(',', '.', '!', '?', ';', ':', '"', '\'', '\u201C', '\u201D', '\u2018', '\u2019', '(', ')')
        if (collapsed.length < 2) return null

        val rawTokens = collapsed.split(' ').filter { it.isNotBlank() }
        // Trim leading articles/conjunctions/pronouns that may have been captured
        val trimmedTokens = rawTokens.dropWhile { tok ->
            val low = tok.lowercase(Locale.ROOT).trimEnd('.')
            low in LEADING_STOPWORDS || low in PRONOUN_SET
        }.takeWhile { tok ->
            val low = tok.lowercase(Locale.ROOT).trimEnd('.')
            low !in TRAILING_STOPWORDS && low !in SPEECH_VERBS_SET
        }
        if (trimmedTokens.isEmpty() || trimmedTokens.size > 4) return null

        val candidate = trimmedTokens.joinToString(" ")
        val lower = candidate.lowercase(Locale.ROOT)
        if (lower in NON_NAME_WORDS || lower in PRONOUN_SET || lower in SPEECH_VERBS_SET) return null
        // Plurals of common nouns: "gates", "awakeners", "heroes". Collapsing the plural
        // first means one entry in the list covers both forms.
        if (lower.endsWith("s") && lower.length > 3) {
            val singular = when {
                lower.endsWith("ies") -> lower.dropLast(3) + "y"
                lower.endsWith("es") -> lower.dropLast(2)
                else -> lower.dropLast(1)
            }
            if (singular in NON_NAME_WORDS || lower.dropLast(1) in NON_NAME_WORDS) return null
        }
        if (trimmedTokens.size == 1 && lower in HONORIFIC_ONLY_WORDS) return null
        if (!trimmedTokens.first()[0].isUpperCase()) return null
        return candidate
    }

    private fun stripLeadingHonorific(name: String): String {
        val tokens = name.trim().split(Regex("\\s+"))
        if (tokens.size <= 1) return name.trim()
        val twoWordTitle = "${tokens[0]} ${tokens[1]}".lowercase(Locale.ROOT).trimEnd('.')
        if (twoWordTitle in TWO_WORD_HONORIFICS && tokens.size >= 3) {
            return tokens.drop(2).joinToString(" ")
        }
        val oneWordTitle = tokens[0].lowercase(Locale.ROOT).trimEnd('.')
        if (oneWordTitle in SINGLE_WORD_HONORIFICS && tokens.size >= 2) {
            return tokens.drop(1).joinToString(" ")
        }
        return name.trim()
    }

    private fun extractLeadingHonorific(name: String): String? {
        val tokens = name.trim().split(Regex("\\s+"))
        if (tokens.size <= 1) return null
        val twoWord = "${tokens[0]} ${tokens[1]}".lowercase(Locale.ROOT).trimEnd('.')
        if (twoWord in TWO_WORD_HONORIFICS && tokens.size >= 3) {
            return "${tokens[0]} ${tokens[1]}"
        }
        val oneWord = tokens[0].lowercase(Locale.ROOT).trimEnd('.')
        if (oneWord in SINGLE_WORD_HONORIFICS && tokens.size >= 2) {
            return tokens[0]
        }
        return null
    }

    private fun extractGivenNameToken(name: String): String {
        val stripped = stripLeadingHonorific(name)
        return stripped.split(Regex("\\s+")).firstOrNull().orEmpty()
    }

    private fun containsWholeTerm(haystackLower: String, termLower: String): Boolean {
        val escaped = Regex.escape(termLower)
        return Regex("""(?<![a-z])$escaped(?![a-z])""").containsMatchIn(haystackLower)
    }

    private fun containsDialogueQuotes(text: String): Boolean {
        return text.contains('"') || text.contains('\u201C') || text.contains('\u201D') ||
            text.contains('\u00AB') || text.contains('\u300C')
    }

    private fun stripOuterQuotes(text: String): String {
        return text.trim().trim('"', '\u201C', '\u201D', '\u2018', '\u2019', '\u00AB', '\u00BB', '\u300C', '\u300D').trim()
    }

    private fun tokenOverlapRatio(a: String, b: String): Float {
        val tokensA = a.lowercase(Locale.ROOT).split(Regex("[^a-z0-9']+")).filter { it.length >= 2 }.toSet()
        val tokensB = b.lowercase(Locale.ROOT).split(Regex("[^a-z0-9']+")).filter { it.length >= 2 }.toSet()
        if (tokensA.isEmpty() || tokensB.isEmpty()) return 0f
        val intersection = tokensA.intersect(tokensB).size
        return intersection.toFloat() / minOf(tokensA.size, tokensB.size).toFloat()
    }

    companion object {
        private val SPEECH_VERBS = listOf(
            "said", "asked", "replied", "answered", "whispered", "shouted", "yelled",
            "muttered", "murmured", "snorted", "laughed", "exclaimed", "growled",
            "sighed", "snapped", "called", "cried", "screamed", "hissed", "groaned",
            "grunted", "stammered", "stuttered", "barked", "roared", "bellowed",
            "retorted", "countered", "added", "continued", "began", "explained",
            "announced", "declared", "stated", "remarked", "observed", "noted",
            "insisted", "demanded", "ordered", "commanded", "pleaded", "begged",
            "urged", "warned", "advised", "suggested", "proposed", "offered",
            "promised", "swore", "vowed", "admitted", "confessed", "conceded",
            "agreed", "confirmed", "denied", "objected", "protested", "complained",
            "whined", "grumbled", "scoffed", "sneered", "mocked", "taunted",
            "teased", "joked", "chuckled", "giggled", "sobbed", "wept", "wailed",
            "gasped", "panting", "panted", "breathed", "rasped", "croaked",
            "drawled", "purred", "cooed", "chirped", "piped", "blurted",
            "interrupted", "interjected", "echoed", "repeated", "inquired", "queried",
            "questioned", "wondered", "mused", "pondered", "thought", "intoned", "chanted"
        )
        private val SPEECH_VERBS_SET = SPEECH_VERBS.toSet()
        private val SPEECH_VERB_ALT = SPEECH_VERBS.joinToString("|")

        private val TITLE_PREFIX_ALT =
            "(?:(?:Senior|Junior|Martial|Grand|Great|High|First|Second|Third|Young|Old|Little| Sect|Supreme|Heavenly|Demon|Immortal|Divine|Royal|Crown|Vice)\\s+)?" +
                "(?:Elder|Master|Sister|Brother|Uncle|Aunt|Nephew|Niece|Patriarch|Matriarch|Ancestor|Leader|Lord|Lady|Sir|Madam|Madame|Dame|Duke|Duchess|Count|Countess|Baron|Baroness|Prince|Princess|King|Queen|Emperor|Empress|Consort|Concubine|General|Captain|Commander|Lieutenant|Sergeant|Officer|Doctor|Dr\\.|Professor|Prof\\.|Mr\\.|Mrs\\.|Ms\\.|Miss|Father|Mother|Saint|Saintess|Fairy)"

        // Name phrase: optional title prefix + 1 to 3 capitalized words
        private val NAME_PHRASE_PATTERN =
            """(?:$TITLE_PREFIX_ALT\s+)?[A-Z][a-zA-Z'-]{1,22}(?:\s+[A-Z][a-zA-Z'-]{1,22}){0,2}"""

        private val POST_PRONOUN_VERB_REGEX = Regex(
            """^[,.;:!\?\s\u2014-]*\b(he|she|i|they)\s+($SPEECH_VERB_ALT)\b""",
            RegexOption.IGNORE_CASE
        )
        private val POST_VERB_PRONOUN_REGEX = Regex(
            """^[,.;:!\?\s\u2014-]*\b($SPEECH_VERB_ALT)\s+(he|she)\b""",
            RegexOption.IGNORE_CASE
        )
        private val POST_SUBJECT_VERB_REGEX = Regex(
            """^[,.;:!\?\s\u2014-]*($NAME_PHRASE_PATTERN)\s+(?:[a-z]+ly\s+)?($SPEECH_VERB_ALT)\b"""
        )
        private val POST_VERB_SUBJECT_REGEX = Regex(
            """^[,.;:!\?\s\u2014-]*(?:[a-z]+ly\s+)?(?i:($SPEECH_VERB_ALT))\s+($NAME_PHRASE_PATTERN)"""
        )

        private val PRE_SUBJECT_VERB_REGEX = Regex(
            """($NAME_PHRASE_PATTERN)\s+(?:[a-z]+ly\s+)?(?i:($SPEECH_VERB_ALT))\s*[,:;]?\s*$"""
        )
        private val PRE_PRONOUN_VERB_REGEX = Regex(
            """\b(?i:(he|she|i))\s+(?:[a-z]+ly\s+)?(?i:($SPEECH_VERB_ALT))\s*[,:;]?\s*$"""
        )

        // Vocative regexes inside dialogue quotes
        private val VOCATIVE_NAME_CAPTURE = """($NAME_PHRASE_PATTERN)"""
        private val VOCATIVE_REGEXES = listOf(
            // ", Marcus." / ", Marcus?" / ", Marcus!" / ", Senior Sister Mei,"
            Regex(""",\s+$VOCATIVE_NAME_CAPTURE\s*[.!?,;:]?$"""),
            Regex(""",\s+$VOCATIVE_NAME_CAPTURE\s*,\s+"""),
            // "Marcus, listen to me" / "Elder Chen! Wait!" (Start of quote followed by comma/exclamation + lowercase or pronoun/imperative)
            Regex("""^$VOCATIVE_NAME_CAPTURE,\s+(?:[a-z]|I\b|you\b|we\b|don't\b|do\b|please\b|listen\b|wait\b|stop\b|look\b|come\b|what\b|why\b|how\b|where\b|when\b|who\b)"""),
            // Greeting + Name: "Hey Marcus", "Listen to me, Marcus", "Thank you, Elena"
            Regex("""\b(?i:hey|hello|hi|dear|listen|thank\s+you|thanks|sorry|forgive\s+me|pardon\s+me|excuse\s+me|goodbye|farewell|welcome|greetings|wait|stop|look),\s*$VOCATIVE_NAME_CAPTURE\b"""),
            Regex("""\b(?i:hey|hello|hi|greetings|yo)\s+$VOCATIVE_NAME_CAPTURE\b""")
        )

        private val ACTION_BEAT_VERBS = listOf(
            "nodded", "shook", "smiled", "frowned", "grinned", "scowled", "glared", "stared",
            "stepped", "walked", "turned", "looked", "glanced", "gazed", "stroked", "clenched",
            "raised", "lowered", "crossed", "folded", "leaned", "stood", "sat", "rose", "knelt",
            "bowed", "waved", "pointed", "gestured", "shrugged", "blinked", "winked", "Cleared",
            "cleared", "narrowed", "widened", "tilted", "cocked", "snorted", "chuckled",
            "laughed", "sighed", "groaned", " gasped", "paused", "hesitated", "drew", "sheathed",
            "unsheathed", "grabbed", "seized", "clutched", "gripped", "slammed", "pounded",
            "tapped", "rubbed", "wiped", "brushed", "pushed", "pulled", "threw", "tossed"
        ).joinToString("|")

        private val SUBJECT_ACTION_BEAT_REGEX = Regex(
            """($NAME_PHRASE_PATTERN)\s+(?:[a-z]+ly\s+)?(?i:($ACTION_BEAT_VERBS))\b"""
        )
        private val PRONOUN_ACTION_BEAT_REGEX = Regex(
            """\b(?i:(he|she))\s+(?:[a-z]+ly\s+)?(?i:($ACTION_BEAT_VERBS))\b"""
        )

        private val CANDIDATE_PROPER_NAME_REGEX = Regex(
            """\b($NAME_PHRASE_PATTERN)\b"""
        )

        private val MALE_PRONOUN_TOKEN_REGEX = Regex("""\b(he|him|his|himself)\b""", RegexOption.IGNORE_CASE)
        private val FEMALE_PRONOUN_TOKEN_REGEX = Regex("""\b(she|her|hers|herself)\b""", RegexOption.IGNORE_CASE)

        private val STATIVE_NON_SPEAKER_VERBS = setOf(
            "slept", "died", "vanished", "disappeared", "ignored"
        )

        private val PRONOUN_SET = setOf(
            "i", "me", "my", "mine", "myself",
            "you", "your", "yours", "yourself",
            "he", "him", "his", "himself",
            "she", "her", "hers", "herself",
            "it", "its", "itself",
            "we", "us", "our", "ours", "ourselves",
            "they", "them", "their", "theirs", "themselves",
            "who", "whom", "whose", "which", "that", "this", "these", "those"
        )

        private val LEADING_STOPWORDS = setOf(
            "the", "a", "an", "and", "but", "or", "nor", "for", "yet", "so",
            "when", "while", "as", "after", "before", "until", "since", "because",
            "if", "unless", "though", "although", "even", "then", "now", "here",
            "there", "where", "Sudden", "suddenly", "finally", "meanwhile",
            "however", "therefore", "moreover", "besides", "instead", "otherwise",
            "inside", "outside", "behind", "beside", "beyond", "above", "below",
            "under", "over", "across", "through", "toward", "towards", "upon",
            "with", "without", "from", "into", "onto", "Only", "only", "just", "even"
        )

        private val TRAILING_STOPWORDS = setOf(
            "and", "or", "but", "who", "whom", "whose", "which", "that", "as",
            "while", "when", "before", "after", "with", "without", "in", "on",
            "at", "to", "from", "by", "of", "for", "had", "has", "have", "was",
            "were", "is", "are", "did", "does", "would", "could", "should", "might"
        )

        private val VOCATIVE_GREETINGS = setOf(
            "hey", "hello", "hi", "yes", "no", "well", "oh", "ah", "ugh", "alas",
            "wait", "stop", "listen", "look", "come", "go", "please", "thanks", "sorry"
        )

        private val NON_NAME_WORDS = setOf(
            "the", "and", "but", "for", "nor", "yet", "so", "not", "yes", "no",
            "what", "why", "how", "when", "where", "who", "which", "that", "this",
            "these", "those", "there", "here", "then", "now", "just", "only",
            "very", "too", "also", "even", "still", "already", "always", "never",
            "sometimes", "often", "perhaps", "maybe", "probably", "certainly",
            "surely", "indeed", "really", "actually", "suddenly", "finally",
            "quickly", "slowly", "quietly", "loudly", "softly", "gently",
            "chapter", "prologue", "epilogue", "part", "book", "volume", "section",
            "monday", "tuesday", "wednesday", "thursday", "friday", "saturday", "sunday",
            "january", "february", "march", "april", "June", "july", "august",
            "september", "october", "november", "december",
            "everyone", "everybody", "someone", "somebody", "anyone", "anybody",
            "no", "nobody", "nothing", "everything", "something", "anything",
            "one", "two", "three", "four", "five", "first", "second", "third",
            "heaven", "earth", "hell", "god", "gods", "sect", "clan", "empire",
            "kingdom", "palace", "temple", "hall", "pavilion", "peak", "mountain",
            "city", "town", "village", "forest", "river", "sea", "ocean",
            "narrator", "listen", "wait", "stop", "look", "run", "help", "silence",
            // Words that were coming back as characters. Common nouns first, then the
            // fantasy vocabulary a cultivation or litrpg novel throws around, then the
            // prepositions and adverbs that only looked like names because they opened a
            // sentence ("Along the road...", "Above them...").
            "gate", "gates", "door", "doors", "wall", "walls", "floor", "ground",
            "hero", "heroes", "villain", "awakener", "awakeners", "awakened", "awakening",
            "system", "system's", "level", "levels", "skill", "skills", "quest", "quests",
            "dungeon", "dungeons", "monster", "monsters", "beast", "beasts", "demon",
            "demons", "spirit", "spirits", "sword", "blade", "weapon", "armor", "shield",
            "cultivator", "cultivators", "disciple", "disciples", "master", "masters",
            "elder", "elders", "senior", "junior", "sect", "sects", "clan", "clans",
            "family", "families", "guard", "guards", "soldier", "soldiers", "captain",
            "king", "kings", "queen", "prince", "princess", "lord", "lady", "sir", "madam",
            "father", "mother", "brother", "sister", "son", "daughter", "child", "children",
            "man", "men", "woman", "women", "boy", "girl", "person", "people", "crowd",
            "voice", "voices", "eyes", "hand", "hands", "head", "face", "heart", "body",
            "moment", "second", "minute", "hour", "day", "night", "morning", "evening",
            "light", "dark", "darkness", "shadow", "shadows", "fire", "water", "wind",
            "stone", "blood", "death", "life", "world", "sky", "stars", "moon", "sun",
            "along", "above", "across", "after", "against", "around", "before", "behind",
            "below", "beneath", "beside", "between", "beyond", "during", "inside",
            "outside", "over", "under", "toward", "towards", "through", "within", "without",
            "again", "almost", "already", "away", "back", "down", "even", "ever", "far",
            "forward", "here", "however", "instead", "later", "meanwhile", "more", "most",
            "much", "next", "once", "otherwise", "perhaps", "soon", "still", "such",
            "though", "together", "until", "upon", "very", "while", "yet", "yes", "well",
            "now", "today", "tomorrow", "yesterday", "suddenly", "finally", "somehow"
        )

        private val TWO_WORD_HONORIFICS = setOf(
            "senior sister", "junior sister", "martial sister",
            "senior brother", "junior brother", "martial brother",
            "martial uncle", "martial aunt", "martial nephew", "martial niece",
            "young master", "young miss", "young lady", "young lord",
            "old master", "old madam", "old ancestor", "old monster",
            "grand elder", "great elder", "high elder", "first elder", "second elder", "third elder",
            "sect master", "sect leader", "clan leader", "hall master", "peak master", "pavilion master",
            "crown prince", "crown princess", "imperial consort", "divine doctor"
        )

        private val SINGLE_WORD_HONORIFICS = setOf(
            "mr", "mrs", "ms", "miss", "mx", "dr", "doctor", "prof", "professor",
            "sir", "madam", "madame", "dame", "lord", "lady", "duke", "duchess",
            "count", "countess", "earl", "viscount", "baron", "baroness",
            "king", "queen", "prince", "princess", "emperor", "empress", "consort",
            "elder", "master", "patriarch", "matriarch", "ancestor",
            "brother", "sister", "uncle", "aunt", "father", "mother",
            "captain", "general", "commander", "lieutenant", "sergeant", "admiral", "colonel", "major",
            "saint", "saintess", "fairy"
        )

        private val HONORIFIC_ONLY_WORDS = SINGLE_WORD_HONORIFICS + setOf(
            "senior", "junior", "martial", "young", "old", "grand", "great", "supreme"
        )

        private val FEMALE_HONORIFICS = listOf(
            "senior sister", "junior sister", "martial sister", "martial aunt", "martial niece",
            "young miss", "young lady", "old madam", "crown princess", "imperial consort",
            "mrs.", "mrs", "ms.", "ms", "miss", "madam", "madame", "dame", "lady",
            "duchess", "countess", "baroness", "queen", "princess", "empress", "consort", "concubine",
            "matriarch", "saintess", "fairy", "sister", "aunt", "mother", "goddess"
        )

        private val MALE_HONORIFICS = listOf(
            "senior brother", "junior brother", "martial brother", "martial uncle", "martial nephew",
            "young master", "young lord", "old master", "crown prince",
            "mr.", "mr", "sir", "lord", "duke", "count", "earl", "viscount", "baron",
            "king", "prince", "emperor", "patriarch", "brother", "uncle", "father"
        )

        private val FEMALE_NAME_LEXICON = setOf(
            "elena", "aria", "mei", "linn", "lyra", "claire", "clara", "sarah", "sara",
            "emma", "olivia", "sophia", "isabella", "mia", "charlotte", "amelia", "harper",
            "evelyn", "abigail", "emily", "elizabeth", "mila", "ella", "avery", "sofia",
            "camila", "SCARLETT", "scarlett", "victoria", "madison", "luna", "grace", "chloe",
            "penelope", "layla", "riley", "zoey", "nora", "lily", "eleanor", "hannah",
            "lillian", "addison", "aubrey", "ellie", "stella", "natalie", "zoe", "leah",
            "hazel", "violet", "aurora", "savannah", "audrey", "brooklyn", "bella", "claire",
            "skylar", "lucy", "paisley", "everly", "anna", "caroline", "nova", "genesis",
            "emilia", "kennedy", "samantha", "maya", "willow", "kinsley", "naomi", "aaliyah",
            "elena", "sarah", "alice", "rachel", "rebecca", "jessica", "jennifer", "amanda",
            "melissa", "nicole", "michelle", "KIM", "kim", "amy", "angela", "helen", "diana",
            "ruth", "rose", "iris", "ivy", "jade", "ruby", "pearl", "qing", "xue", "yan",
            "yao", "wan", "ning", "rou", "lan", "ying", "fei", "yu", "zi", "ling", "yun",
            "catherine", "katherine", "kate", "mary", "margaret", "anne", "jane", "susan"
        )

        private val MALE_NAME_LEXICON = setOf(
            "marcus", "chen", "lin", "feng", "arthur", "john", "james", "robert", "michael",
            "william", "david", "richard", "joseph", "thomas", "charles", "christopher",
            "daniel", "matthew", "anthony", "mark", "donald", "steven", "paul", "andrew",
            "joshua", "kenneth", "kevin", "brian", "george", "edward", "ronald", "timothy",
            "jason", "jeffrey", "ryan", "jacob", "gary", "nicholas", "eric", "jonathan",
            "stephen", "larry", "justin", "scott", "brandon", "benjamin", "samuel", "gregory",
            "alexander", "frank", "patrick", "raymond", "jack", "dennis", "jerry", "tyler",
            "aaron", "jose", "adam", "henry", "nathan", "douglas", "zachary", "peter",
            "kyle", "walter", "ethan", "jeremy", "harold", "keith", "christian", "roger",
            "noah", "gerald", "carl", "terry", "sean", "austin", "carl", "lucas", "liam",
            "mason", "logan", "oliver", "elijah", "aiden", "jackson", "sebastian", "mateo",
            "owen", "wyatt", "luke", "jayden", "dylan", "grayson", "levi", "isaac", "gabriel",
            "julian", "leo", "jaxon", "lincoln", "hao", "long", "wei", "jian", "xuan",
            "tian", "ming", "han", "zhao", "kai", "yang", "victor", "vincent", "leon", "roland"
        )
    }
}
